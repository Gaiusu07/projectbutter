package com.butter.opt.chunk;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.ShaderPipelineHints;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.opt.visibility.VisibilityContextMode;
import com.butter.opt.visibility.VisibilityContextTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Selectively skips generating buried terrain meshes strictly below the player's feet
 * ({@code y < floor(playerY) - 1}) in {@code MAIN_VIEW} unless an opening, air gap, or
 * transparent/translucent sightline (glass, water, leaves, iron bars, trapdoors) is
 * detected within {@code belowFeetVisibilityRadius}.
 * <p>
 * When the player descends, moves toward a previously skipped section, or opens a passage
 * downward, cut sections are immediately prioritized and rescheduled for meshing. Shadow
 * passes ({@code SHADOW_VIEW} when {@code requiresShadowPass == true}) are never cut.
 */
public final class BelowFeetSelectiveMesher {
	private static final int MAX_TRACKED_CUT_SECTIONS = 4096;
	private static final boolean RETIRED = true;
	private static final int MAX_RESCHEDULES_PER_TICK = 12;

	private static final BelowFeetSelectiveMesher INSTANCE = new BelowFeetSelectiveMesher();

	private final ThreadLocal<SectionCutContext> threadContext =
		ThreadLocal.withInitial(SectionCutContext::new);
	private final ConcurrentHashMap<Long, Integer> cutSectionsByMaxY = new ConcurrentHashMap<>();
	private final AtomicBoolean fallbackTripped = new AtomicBoolean(false);
	private final AtomicLong totalSkippedBlocks = new AtomicLong(0L);
	private final AtomicLong totalRescheduledSections = new AtomicLong(0L);

	private volatile boolean playerStateValid = false;
	private volatile double playerX = 0.0;
	private volatile double playerY = 64.0;
	private volatile double playerZ = 0.0;
	private volatile int playerFeetY = 64;

	private int lastScheduledCheckFeetY = Integer.MIN_VALUE;
	private double lastScheduledCheckX = 0.0;
	private double lastScheduledCheckZ = 0.0;

	private BelowFeetSelectiveMesher() {
		ButterConfigManager.addListener(ignored -> fallbackTripped.set(false));
	}

	public static BelowFeetSelectiveMesher getInstance() {
		return INSTANCE;
	}

	public boolean isEnabled() {
		// Retired: the block-level cut removed exposed cliff and hillside faces (holes in the world
		// when seen from above). Section-level SurfaceCaveCuller replaces it.
		if (RETIRED) {
			return false;
		}
		if (fallbackTripped.get()) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled || !config.visibility.belowFeetMeshGenerationCut) {
			return false;
		}
		ShaderPipelineHints hints = ButterVulkanApi.getInstance().getActivePipelineHints();
		if (hints.requiresShadowPass() && VisibilityContextTracker.getMode() == VisibilityContextMode.SHADOW_VIEW) {
			return false;
		}
		return !hints.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.BELOW_FEET_MESH_CUT);
	}

	/**
	 * Updates player coordinates each client tick and prioritizes re-meshing for any
	 * cut below-feet subchunk newly exposed by movement, descending, or digging openings.
	 */
	public void onClientTick(Minecraft mc) {
		if (mc == null || mc.player == null || mc.level == null) {
			return;
		}
		try {
			double px = mc.player.getX();
			double py = mc.player.getY();
			double pz = mc.player.getZ();
			int feetY = (int) Math.floor(py);

			this.playerX = px;
			this.playerY = py;
			this.playerZ = pz;
			this.playerFeetY = feetY;
			this.playerStateValid = true;

			if (!isEnabled() || cutSectionsByMaxY.isEmpty()) {
				lastScheduledCheckFeetY = feetY;
				lastScheduledCheckX = px;
				lastScheduledCheckZ = pz;
				return;
			}

			int radius = Math.max(4, ButterConfigManager.get().visibility.belowFeetVisibilityRadius);
			boolean descended = lastScheduledCheckFeetY != Integer.MIN_VALUE && feetY < lastScheduledCheckFeetY;
			double movedHorizSq = (px - lastScheduledCheckX) * (px - lastScheduledCheckX)
				+ (pz - lastScheduledCheckZ) * (pz - lastScheduledCheckZ);
			boolean lookingDown = mc.player.getXRot() > 28.0f;
			boolean playerOverTransparent = hasTransparentOpeningAtFeet(mc.level, px, feetY, pz);

			if (!descended && movedHorizSq < 4.0 && !(lookingDown && playerOverTransparent)) {
				return;
			}

			lastScheduledCheckFeetY = feetY;
			lastScheduledCheckX = px;
			lastScheduledCheckZ = pz;

			double unlockDistSq = (radius + 16.0) * (radius + 16.0);
			List<Long> candidates = new ArrayList<>();
			for (Map.Entry<Long, Integer> entry : cutSectionsByMaxY.entrySet()) {
				long sectionNode = entry.getKey();
				int secMaxY = entry.getValue();
				double cx = SectionPos.sectionToBlockCoord(SectionPos.x(sectionNode)) + 8.0;
				double cz = SectionPos.sectionToBlockCoord(SectionPos.z(sectionNode)) + 8.0;
				double dx = cx - px;
				double dz = cz - pz;
				double horizSq = dx * dx + dz * dz;

				boolean verticallyUnlocked = secMaxY >= (feetY - 1);
				boolean sightlineUnlocked = (lookingDown || descended || playerOverTransparent)
					&& horizSq <= unlockDistSq
					&& secMaxY >= (feetY - 18);

				if (verticallyUnlocked || sightlineUnlocked) {
					candidates.add(sectionNode);
				}
			}

			if (candidates.isEmpty()) {
				return;
			}

			candidates.sort(Comparator.comparingDouble(node -> {
				double cx = SectionPos.sectionToBlockCoord(SectionPos.x(node)) + 8.0;
				double cy = SectionPos.sectionToBlockCoord(SectionPos.y(node)) + 8.0;
				double cz = SectionPos.sectionToBlockCoord(SectionPos.z(node)) + 8.0;
				return (cx - px) * (cx - px) + (cy - py) * (cy - py) + (cz - pz) * (cz - pz);
			}));

			ClientLevel level = mc.level;
			LevelRenderer levelRenderer = mc.levelRenderer;
			ViewArea viewArea = levelRenderer != null ? levelRenderer.viewArea() : null;
			SectionOcclusionGraph occlusionGraph = levelRenderer != null ? levelRenderer.sectionOcclusionGraph() : null;
			BlockPos.MutableBlockPos originPos = new BlockPos.MutableBlockPos();

			int scheduled = 0;
			for (int i = 0; i < candidates.size() && scheduled < MAX_RESCHEDULES_PER_TICK; i++) {
				long sectionNode = candidates.get(i);
				cutSectionsByMaxY.remove(sectionNode);

				int sx = SectionPos.x(sectionNode);
				int sy = SectionPos.y(sectionNode);
				int sz = SectionPos.z(sectionNode);
				level.setSectionDirtyWithNeighbors(sx, sy, sz);

				if (viewArea != null && occlusionGraph != null) {
					originPos.set(SectionPos.sectionToBlockCoord(sx), SectionPos.sectionToBlockCoord(sy), SectionPos.sectionToBlockCoord(sz));
					SectionRenderDispatcher.RenderSection renderSection = viewArea.getRenderSectionAt(originPos);
					if (renderSection != null) {
						occlusionGraph.schedulePropagationFrom(renderSection);
					}
				}
				scheduled++;
				totalRescheduledSections.incrementAndGet();
			}
		} catch (Throwable t) {
			tripFallback("onClientTick", t);
		}
	}

	/**
	 * Initializes below-feet selective cut state for the currently compiling subchunk.
	 */
	public void beginSection(SectionPos sectionPos, RenderSectionRegion region) {
		SectionCutContext ctx = threadContext.get();
		ctx.clear();
		if (sectionPos == null || !playerStateValid || !isEnabled()) {
			return;
		}
		try {
			int minY = SectionPos.sectionToBlockCoord(sectionPos.getY());
			int maxY = minY + 15;
			int feetY = this.playerFeetY;

			// Any section intersecting or above player's feet level stays unconditionally enabled.
			if (maxY >= feetY - 1) {
				ctx.active = true;
				ctx.sectionNode = sectionPos.asLong();
				ctx.sectionMaxY = maxY;
				ctx.feetCutY = feetY - 1;
				ctx.sectionExempt = true;
				return;
			}

			int radius = Math.max(4, ButterConfigManager.get().visibility.belowFeetVisibilityRadius);
			double cx = SectionPos.sectionToBlockCoord(sectionPos.getX()) + 8.0;
			double cz = SectionPos.sectionToBlockCoord(sectionPos.getZ()) + 8.0;
			double horizDistSq = (cx - playerX) * (cx - playerX) + (cz - playerZ) * (cz - playerZ);
			boolean withinSightRadius = horizDistSq <= (radius + 16.0) * (radius + 16.0);

			boolean exempt = false;
			if (region != null) {
				exempt = hasOpenOrTransparentExposure(region, sectionPos, withinSightRadius);
			}

			ctx.active = true;
			ctx.sectionNode = sectionPos.asLong();
			ctx.sectionMaxY = maxY;
			ctx.feetCutY = feetY - 1;
			ctx.sectionExempt = exempt;
			ctx.withinSightRadius = withinSightRadius;
		} catch (Throwable t) {
			ctx.clear();
			tripFallback("beginSection", t);
		}
	}

	public void endSection() {
		SectionCutContext ctx = threadContext.get();
		if (ctx.localSkippedBlocks > 0) {
			totalSkippedBlocks.addAndGet(ctx.localSkippedBlocks);
		}
		ctx.clear();
	}

	/**
	 * Returns {@code true} when vertex generation for {@code state} at {@code pos} can be
	 * safely omitted because it lies strictly buried below the player's feet without an opening
	 * or transparent sightline.
	 */
	public boolean shouldSkipBlockBelowFeet(BlockAndTintGetter getter, BlockPos pos, BlockState state) {
		SectionCutContext ctx = threadContext.get();
		if (!ctx.active || ctx.sectionExempt || fallbackTripped.get() || pos == null || state == null) {
			return false;
		}
		if (pos.getY() >= ctx.feetCutY) {
			return false;
		}
		// Never cut custom/dynamic mod blocks, fluids, non-full shapes, or block entities.
		if (!PrimitiveCubeAoMesher.isSimpleOpaqueCube(state)) {
			return false;
		}
		try {
			// If immediately touching an air gap or transparent/translucent block (within sight radius),
			// keep geometry intact so shafts, stairs, glass floors, and water beds remain seamless.
			if (ctx.withinSightRadius && getter != null && isExposedToTransparentNeighbor(getter, pos, ctx.probePos)) {
				return false;
			}
			if (!ctx.cutRecorded) {
				recordCutSection(ctx.sectionNode, ctx.sectionMaxY);
				ctx.cutRecorded = true;
			}
			ctx.localSkippedBlocks++;
			return true;
		} catch (Throwable t) {
			tripFallback("shouldSkipBlockBelowFeet", t);
			return false;
		}
	}

	public void reset() {
		cutSectionsByMaxY.clear();
		threadContext.get().clear();
		playerStateValid = false;
		lastScheduledCheckFeetY = Integer.MIN_VALUE;
		fallbackTripped.set(false);
	}

	public void tripFallback(String stage, Throwable error) {
		if (fallbackTripped.compareAndSet(false, true)) {
			com.butter.metrics.ButterDiagnostics.getInstance().recordFallback();
			ButterClientMod.LOGGER.warn(
				"[Butter] BelowFeetSelectiveMesher tripped safe vanilla fallback at {}: {}",
				stage,
				error != null ? error.getMessage() : "unknown error",
				error
			);
		}
	}

	public long getTotalSkippedBlocks() {
		return totalSkippedBlocks.get();
	}

	public long getTotalRescheduledSections() {
		return totalRescheduledSections.get();
	}

	public int getTrackedCutSectionCount() {
		return cutSectionsByMaxY.size();
	}

	private void recordCutSection(long sectionNode, int sectionMaxY) {
		if (cutSectionsByMaxY.size() >= MAX_TRACKED_CUT_SECTIONS) {
			Iterator<Long> it = cutSectionsByMaxY.keySet().iterator();
			int removed = 0;
			while (it.hasNext() && removed < 256) {
				it.next();
				it.remove();
				removed++;
			}
		}
		cutSectionsByMaxY.putIfAbsent(sectionNode, sectionMaxY);
	}

	private static boolean hasTransparentOpeningAtFeet(ClientLevel level, double px, int feetY, double pz) {
		int bx = (int) Math.floor(px);
		int bz = (int) Math.floor(pz);
		BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				probe.set(bx + dx, feetY - 1, bz + dz);
				BlockState below = level.getBlockState(probe);
				if (below.isAir() || !below.canOcclude() || !below.isSolidRender() || !below.getFluidState().isEmpty()) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean hasOpenOrTransparentExposure(
		RenderSectionRegion region,
		SectionPos sectionPos,
		boolean withinSightRadius
	) {
		int baseX = SectionPos.sectionToBlockCoord(sectionPos.getX());
		int baseY = SectionPos.sectionToBlockCoord(sectionPos.getY());
		int baseZ = SectionPos.sectionToBlockCoord(sectionPos.getZ());
		BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();

		// Sample the section's upper boundary (and one block above) for physical openings
		// or translucent/transparent passages (glass, water, leaves, grates, trapdoors).
		int nonSolidSamples = 0;
		for (int lx = 2; lx <= 14; lx += 4) {
			for (int lz = 2; lz <= 14; lz += 4) {
				probe.set(baseX + lx, baseY + 16, baseZ + lz);
				BlockState aboveCap = region.getBlockState(probe);
				if (aboveCap.isAir() || !aboveCap.canOcclude() || !aboveCap.isSolidRender()) {
					nonSolidSamples++;
					if (withinSightRadius || nonSolidSamples >= 2) {
						return true;
					}
				}
			}
		}
		return false;
	}

	private static boolean isExposedToTransparentNeighbor(
		BlockAndTintGetter getter,
		BlockPos pos,
		BlockPos.MutableBlockPos probe
	) {
		int x = pos.getX();
		int y = pos.getY();
		int z = pos.getZ();

		probe.set(x, y + 1, z);
		BlockState above = getter.getBlockState(probe);
		if (above != null && (!above.isSolidRender() || !above.canOcclude() || !above.getFluidState().isEmpty())) {
			return true;
		}
		return false;
	}

	private static final class SectionCutContext {
		private final BlockPos.MutableBlockPos probePos = new BlockPos.MutableBlockPos();
		private boolean active = false;
		private boolean sectionExempt = true;
		private boolean withinSightRadius = false;
		private boolean cutRecorded = false;
		private int localSkippedBlocks = 0;
		private long sectionNode = 0L;
		private int sectionMaxY = 0;
		private int feetCutY = 0;

		private void clear() {
			this.active = false;
			this.sectionExempt = true;
			this.withinSightRadius = false;
			this.cutRecorded = false;
			this.localSkippedBlocks = 0;
			this.sectionNode = 0L;
			this.sectionMaxY = 0;
			this.feetCutY = 0;
		}
	}
}
