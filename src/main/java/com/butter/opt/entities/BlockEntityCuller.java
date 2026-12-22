package com.butter.opt.entities;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.ShaderPipelineHints;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.learning.WorldPatternLearner;
import com.butter.metrics.ButterDiagnostics;
import com.butter.mixin.visibility.FrustumAccessor;
import com.butter.opt.modpack.ModCompatDetector;
import com.butter.opt.pacing.FramePacingBudget;
import com.butter.metrics.ModCostTracker;
import com.butter.opt.visibility.SectionOcclusionOracle;
import com.butter.opt.visibility.VisibilityContextMode;
import com.butter.opt.visibility.VisibilityContextTracker;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Culls distant, occluded-section, and off-frustum Block Entities using cached
 * {@link BlockEntityCullBox} bounds and zero-allocation {@link FrustumAccessor} tests,
 * preserving global/unlimited modded renderers and configured exclusions.
 */
public final class BlockEntityCuller {
	private static final int GLOBAL_RENDERER_THRESHOLD = 256;
	private static final double NEAR_FRUSTUM_GRACE_SQ = 6.0 * 6.0;
	/** Off-screen renderers may draw outside their section: occlusion only applies past this. */
	private static final double OFFSCREEN_OCCLUSION_MIN_DIST_SQ = 32.0 * 32.0;
	private static final BlockEntityCuller INSTANCE = new BlockEntityCuller();

	private volatile Frustum lastMainFrustum;
	private boolean headHookFired;
	private long postFilteredDrops;
	private final ConcurrentHashMap<BlockEntityType<?>, Boolean> excludedTypeCache =
		new ConcurrentHashMap<>();
	private final ConcurrentHashMap<BlockEntityType<?>, BlockEntityCullBox> cullBoxCache =
		new ConcurrentHashMap<>();

	private long cachedFrameNumber = -1L;
	private boolean cachedEnabled = false;
	private double cachedMaxDistSq = 128.0 * 128.0;
	private double cachedTightMaxDistSq = 96.0 * 96.0;
	private boolean cachedYieldFrustum = false;
	private List<String> cachedExcludedNamespaces = null;

	private BlockEntityCuller() {
		ButterConfigManager.addListener(ignored -> {
			excludedTypeCache.clear();
			cullBoxCache.clear();
			cachedFrameNumber = -1L;
		});
	}

	public static BlockEntityCuller getInstance() {
		return INSTANCE;
	}

	public void updateFrustum(Frustum frustum) {
		if (frustum != null) {
			this.lastMainFrustum = frustum;
		}
	}

	/** The culling frustum of the last extracted frame, or null before the first one. */
	public Frustum getLastMainFrustum() {
		return this.lastMainFrustum;
	}

	public void clearFrustum() {
		this.lastMainFrustum = null;
		WallCuller.getInstance().reset();
		this.excludedTypeCache.clear();
		this.cullBoxCache.clear();
		this.cachedFrameNumber = -1L;
	}

	private void refreshFrameStateIfNeeded() {
		long frame = FramePacingBudget.getInstance().getFrameNumber();
		if (frame == cachedFrameNumber) {
			return;
		}
		cachedFrameNumber = frame;
		ButterConfig config = ButterConfigManager.get();
		boolean active = config.general.modEnabled && config.modpackEntities.blockEntityDistanceCulling;
		if (active) {
			ShaderPipelineHints hints = ButterVulkanApi.getInstance().getActivePipelineHints();
			if (hints.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.BLOCK_ENTITY_DISTANCE_CULLING)
				|| (VisibilityContextTracker.getMode() == VisibilityContextMode.SHADOW_VIEW && hints.requiresShadowPass())) {
				active = false;
			}
		}
		cachedEnabled = active;
		if (!active) {
			return;
		}
		double maxDist = WorldPatternLearner.getInstance()
			.getActiveAdjustments()
			.resolveBlockEntityRenderDistance(config.modpackEntities.blockEntityRenderDistance);
		maxDist = Math.max(16.0, Math.min(256.0, maxDist));
		cachedMaxDistSq = maxDist * maxDist;
		double tightMaxDist = Math.max(24.0, maxDist * 0.75);
		cachedTightMaxDistSq = tightMaxDist * tightMaxDist;
		cachedYieldFrustum = ModCompatDetector.getInstance().shouldYieldBlockEntityFrustumCulling();
		cachedExcludedNamespaces = config.modpackEntities.excludedBlockEntityNamespaces;
	}

	/** Vanilla's per-block-entity hook ({@code tryExtractRenderState} HEAD). */
	public boolean shouldSkipRender(
		BlockEntity blockEntity,
		BlockEntityRenderer<?, ?> renderer,
		Vec3 cameraPos
	) {
		if (blockEntity == null) {
			return false;
		}
		headHookFired = true;
		return shouldSkip(blockEntity.getBlockPos(), blockEntity.getType(), renderer, cameraPos);
	}

	/**
	 * Called around the whole block entity extraction, whoever performs it (some mods, e.g.
	 * Twilight Forest's carminite-lib, replace vanilla's extraction loop and never reach
	 * {@code tryExtractRenderState}). Syncs the frustum before anything is tested.
	 */
	public void beginExtraction(Frustum frustum) {
		updateFrustum(frustum);
		headHookFired = false;
	}

	/**
	 * Drops render states extracted since {@code fromIndex} that Butter would have culled, when the
	 * per-entity hook didn't run during this extraction (it was replaced by another mod).
	 *
	 * @return how many were dropped
	 */
	public int filterExtracted(List<BlockEntityRenderState> states, int fromIndex, BlockEntityRenderDispatcher dispatcher, Vec3 cameraPos) {
		if (headHookFired || states == null || dispatcher == null || cameraPos == null || states.size() <= fromIndex) {
			return 0;
		}
		int write = fromIndex;
		int n = states.size();
		for (int read = fromIndex; read < n; read++) {
			BlockEntityRenderState state = states.get(read);
			boolean drop = false;
			if (state != null) {
				try {
					drop = shouldSkip(state.blockPos, state.blockEntityType, dispatcher.getRenderer(state), cameraPos);
				} catch (Throwable ignored) {
					drop = false;
				}
			}
			if (!drop) {
				if (write != read) {
					states.set(write, state);
				}
				write++;
			}
		}
		int dropped = n - write;
		if (dropped > 0) {
			states.subList(write, n).clear();
			postFilteredDrops += dropped;
		}
		return dropped;
	}

	/** Block entities dropped by {@link #filterExtracted} (the path where another mod owns extraction). */
	public long getPostFilteredDrops() {
		return postFilteredDrops;
	}

	private boolean shouldSkip(BlockPos pos, BlockEntityType<?> type, BlockEntityRenderer<?, ?> renderer, Vec3 cameraPos) {
		if (pos == null || type == null || renderer == null || cameraPos == null) {
			return false;
		}
		if (!Double.isFinite(cameraPos.x) || !Double.isFinite(cameraPos.y) || !Double.isFinite(cameraPos.z)) {
			return false;
		}
		refreshFrameStateIfNeeded();
		if (!cachedEnabled) {
			return false;
		}
		// Only truly global renderers (beacon beams, long-range modded effects) are left alone, and
		// namespaces the user excluded. A renderer that just returns shouldRenderOffScreen() == true
		// (big models drawn past their block) is still culled, with a padded box.
		if (renderer.getViewDistance() >= GLOBAL_RENDERER_THRESHOLD) {
			return false;
		}
		if (isNamespaceExcluded(type, cachedExcludedNamespaces)) {
			return false;
		}

		double cx = pos.getX() + 0.5;
		double cy = pos.getY() + 0.5;
		double cz = pos.getZ() + 0.5;
		double dx = cx - cameraPos.x;
		double dy = cy - cameraPos.y;
		double dz = cz - cameraPos.z;
		double distSq = dx * dx + dy * dy + dz * dz;
		double activeMaxDistSq = FramePacingBudget.getInstance().isOverFrameBudget()
			? cachedTightMaxDistSq
			: cachedMaxDistSq;
		if (distSq > activeMaxDistSq) {
			return culled(type);
		}
		if (distSq <= NEAR_FRUSTUM_GRACE_SQ) {
			return false;
		}

		boolean offScreenRenderer = renderer.shouldRenderOffScreen();
		// Hidden behind terrain or in a cave section culled from the surface. Off-screen renderers
		// can draw outside their own section, so they only lose it when far away.
		if ((!offScreenRenderer || distSq > OFFSCREEN_OCCLUSION_MIN_DIST_SQ)
			&& SectionOcclusionOracle.getInstance().isSectionHidden(SectionPos.blockToSectionCoord(pos.getX()),
				SectionPos.blockToSectionCoord(pos.getY()), SectionPos.blockToSectionCoord(pos.getZ()))) {
			return culled(type);
		}

		Frustum frustum = this.lastMainFrustum;
		if (frustum != null) {
			if (frustum.pointInFrustum(cx, cy, cz)) {
				return false;
			}
			BlockEntityCullBox box = cullBoxCache.get(type);
			if (box == null) {
				box = BlockEntityCullBox.forType(type);
				if (cullBoxCache.size() < 2048) {
					cullBoxCache.putIfAbsent(type, box);
				}
			}
			double pad = offScreenRenderer ? 3.0 : 0.0;
			double minX = pos.getX() + box.minX() - pad;
			double minY = pos.getY() + box.minY() - pad;
			double minZ = pos.getZ() + box.minZ() - pad;
			double maxX = pos.getX() + box.maxX() + pad;
			double maxY = pos.getY() + box.maxY() + pad;
			double maxZ = pos.getZ() + box.maxZ() + pad;
			boolean outside;
			if (frustum instanceof FrustumAccessor fa) {
				int res = fa.butter$cubeInFrustum(minX, minY, minZ, maxX, maxY, maxZ);
				outside = (res != -2 && res != -1);
			} else {
				outside = !frustum.isVisible(new AABB(minX, minY, minZ, maxX, maxY, maxZ));
			}
			if (outside) {
				return culled(type);
			}
		}
		return false;
	}

	private static boolean culled(BlockEntityType<?> type) {
		ButterDiagnostics.getInstance().recordCulledBlockEntity();
		ModCostTracker.getInstance().increment(type, ModCostTracker.BE_CULLED);
		return true;
	}

	/** The user asked for block entities of this mod to be left alone. */
	boolean isExcluded(BlockEntityType<?> type) {
		return isNamespaceExcluded(type, ButterConfigManager.get().modpackEntities.excludedBlockEntityNamespaces);
	}

	private boolean isNamespaceExcluded(BlockEntityType<?> type, List<String> excludedNamespaces) {
		if (excludedNamespaces == null || excludedNamespaces.isEmpty()) {
			return false;
		}
		Boolean cached = excludedTypeCache.get(type);
		if (cached != null) {
			return cached;
		}
		Identifier key = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type);
		boolean excluded = key != null && excludedNamespaces.contains(key.getNamespace());
		if (excludedTypeCache.size() < 2048) {
			excludedTypeCache.putIfAbsent(type, excluded);
		}
		return excluded;
	}
}
