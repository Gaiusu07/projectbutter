package com.butter.opt.visibility;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.EmptyLevelChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Surface cave culling: while the camera is outdoors, sections that lie entirely below the
 * solid ground of their whole neighbourhood are dropped from the visible list, so caves,
 * ores, tunnels and buried terrain under the surface are neither drawn nor compiled.
 *
 * <p>For each chunk column Butter keeps the lowest <em>occluding</em> top block: the first
 * block from the top that is opaque and holds no fluid. Glass, leaves, ice and water are
 * looked through, so a lake bed, a glass floor or a canopy never hides what is below them.
 * A section is buried when its top is below the lowest such block of its chunk and the 8
 * chunks around it, minus a margin. The 3×3 neighbourhood keeps open whatever can be seen
 * through a nearby opening: ravines, cliffs, overhangs and cave mouths lower the minimum.
 *
 * <p>Anything uncertain (chunk not loaded, a column of fluid or glass deeper than the scan)
 * counts as open. Dimensions with a ceiling (the Nether) are never culled.
 */
public final class SurfaceCaveCuller {
	private static final SurfaceCaveCuller INSTANCE = new SurfaceCaveCuller();
	/** Marker for "open": nothing in this chunk's neighbourhood can be culled. */
	private static final int OPEN = Integer.MIN_VALUE;
	private static final int MAX_SCAN_DEPTH = 64;
	/** A buried section must also lie this many blocks below the camera. */
	private static final int CAMERA_DEPTH_MARGIN = 8;
	/**
	 * Floors are recomputed only when invalidated (block change, chunk received) or after this long,
	 * as a safety net for changes that bypass both hooks.
	 */
	private static final long ENTRY_TTL_NANOS = 60_000_000_000L;
	/** Time allowed per cull pass for computing missing floors; the rest waits (counted as open). */
	private static final long RECOMPUTE_BUDGET_NANOS = 400_000L;
	private static final int MIN_RECOMPUTES_PER_CALL = 2;
	/** Area results are rebuilt from the chunk floors this often, so {@link #ENTRY_TTL_NANOS} still reaches them. */
	private static final long AREA_TTL_NANOS = 10_000_000_000L;

	private final Long2IntOpenHashMap chunkFloor = new Long2IntOpenHashMap(2048);
	private final Long2LongOpenHashMap chunkStamp = new Long2LongOpenHashMap(2048);
	/** {@link #areaFloor} results, kept between calls until one of the nine chunks changes. */
	private final Long2IntOpenHashMap areaFloors = new Long2IntOpenHashMap(2048);
	/** Results that lack a floor this call had no time for: good for this call only. */
	private final Long2IntOpenHashMap areaFloorThisCall = new Long2IntOpenHashMap(1024);
	private final LongOpenHashSet removedNodes = new LongOpenHashSet(1024);
	private final BlockPos.MutableBlockPos scratch = new BlockPos.MutableBlockPos();
	private final AtomicBoolean fallbackTripped = new AtomicBoolean(false);
	private final AtomicLong culledTotal = new AtomicLong();
	private ClientLevel lastLevel;
	private long recomputeDeadline;
	private int recomputesThisCall;
	private boolean floorPostponed;
	private long areaFloorsSince;

	private SurfaceCaveCuller() {
		chunkFloor.defaultReturnValue(OPEN);
		chunkStamp.defaultReturnValue(Long.MIN_VALUE);
		areaFloors.defaultReturnValue(Integer.MAX_VALUE);
		areaFloorThisCall.defaultReturnValue(Integer.MAX_VALUE);
		ButterConfigManager.addListener(ignored -> {
			fallbackTripped.set(false);
		});
	}

	public static SurfaceCaveCuller getInstance() {
		return INSTANCE;
	}

	public long getCulledTotal() {
		return culledTotal.get();
	}

	/** True when the last cull pass dropped this section as buried. Main thread. */
	public boolean wasCulled(long sectionNode) {
		return removedNodes.contains(sectionNode);
	}

	public static boolean isEnabled(ButterConfig config) {
		return config.general.modEnabled && config.visibility.surfaceCaveCulling;
	}

	/** Main thread: a block changed, so the floor of its chunk may have changed. */
	public void onBlockChanged(BlockPos pos) {
		onChunkReplaced(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
	}

	/** Main thread: a chunk was (re)loaded from the network. */
	public void onChunkReplaced(int cx, int cz) {
		long key = ChunkPos.pack(cx, cz);
		chunkStamp.remove(key);
		chunkFloor.remove(key);
		forgetAreasAround(cx, cz);
	}

	private void forgetAreasAround(int cx, int cz) {
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				areaFloors.remove(ChunkPos.pack(cx + dx, cz + dz));
			}
		}
	}

	public void reset() {
		chunkFloor.clear();
		chunkStamp.clear();
		areaFloors.clear();
		areaFloorThisCall.clear();
		removedNodes.clear();
		lastLevel = null;
	}

	/**
	 * Removes buried sections from {@code visibleSections} (and the same ones from
	 * {@code nearbySections}). Render thread, camera outdoors only.
	 *
	 * @return the number of sections removed
	 */
	public int cull(
		ClientLevel level,
		List<SectionRenderDispatcher.RenderSection> visibleSections,
		List<SectionRenderDispatcher.RenderSection> nearbySections,
		long cameraSectionNode
	) {
		if (level == null || visibleSections == null || visibleSections.isEmpty() || fallbackTripped.get()) {
			return 0;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!isEnabled(config)) {
			return 0;
		}
		if (level.dimensionType().hasCeiling() || !level.dimensionType().hasSkyLight()) {
			return 0;
		}
		try {
			if (level != lastLevel) {
				reset();
				lastLevel = level;
			}
			int margin = config.visibility.caveCullingMargin;
			long now = System.nanoTime();
			recomputeDeadline = now + RECOMPUTE_BUDGET_NANOS;
			recomputesThisCall = 0;
			areaFloorThisCall.clear();
			if (now - areaFloorsSince > AREA_TTL_NANOS) {
				areaFloors.clear();
				areaFloorsSince = now;
			}
			removedNodes.clear();

			int camX = SectionPos.x(cameraSectionNode);
			int camY = SectionPos.y(cameraSectionNode);
			int camZ = SectionPos.z(cameraSectionNode);
			int camBlockY = SectionPos.sectionToBlockCoord(camY) + 8;
			try {
				net.minecraft.client.Camera camera = net.minecraft.client.Minecraft.getInstance().gameRenderer.mainCamera();
				if (camera != null) {
					camBlockY = net.minecraft.util.Mth.floor(camera.position().y);
				}
			} catch (Throwable ignored) {
			}

			int write = 0;
			int size = visibleSections.size();
			for (int i = 0; i < size; i++) {
				SectionRenderDispatcher.RenderSection section = visibleSections.get(i);
				if (section != null && isBuried(level, section.getSectionNode(), camX, camY, camZ, camBlockY, margin, now)) {
					removedNodes.add(section.getSectionNode());
					continue;
				}
				visibleSections.set(write++, section);
			}
			int removed = size - write;
			if (removed == 0) {
				return 0;
			}
			trimTo(visibleSections, write);
			if (nearbySections != null && !nearbySections.isEmpty()) {
				int nWrite = 0;
				int nSize = nearbySections.size();
				for (int i = 0; i < nSize; i++) {
					SectionRenderDispatcher.RenderSection near = nearbySections.get(i);
					if (near != null && removedNodes.contains(near.getSectionNode())) {
						continue;
					}
					nearbySections.set(nWrite++, near);
				}
				trimTo(nearbySections, nWrite);
			}
			culledTotal.addAndGet(removed);
			return removed;
		} catch (Throwable t) {
			if (fallbackTripped.compareAndSet(false, true)) {
				ButterClientMod.LOGGER.warn("[Butter] Surface cave culling disabled after an error.", t);
			}
			return 0;
		}
	}

	private boolean isBuried(ClientLevel level, long node, int camX, int camY, int camZ, int camBlockY, int margin, long now) {
		int sx = SectionPos.x(node);
		int sy = SectionPos.y(node);
		int sz = SectionPos.z(node);
		// Never the camera's own section or the ones touching it: digging and looking down stay seamless.
		if (Math.abs(sx - camX) <= 1 && Math.abs(sy - camY) <= 1 && Math.abs(sz - camZ) <= 1) {
			return false;
		}
		int floor = areaFloor(level, sx, sz, now);
		if (floor == OPEN) {
			return false;
		}
		int sectionTop = SectionPos.sectionToBlockCoord(sy) + 15;
		// Also below the camera: from the bottom of a ravine or a cave mouth the camera still sees the
		// sky (counts as outdoors) while caves at its own height, further than one chunk, are in view.
		return sectionTop < floor - margin && sectionTop < camBlockY - CAMERA_DEPTH_MARGIN;
	}

	/** Lowest occluding top block across the chunk and its 8 neighbours, or {@link #OPEN}. */
	private int areaFloor(ClientLevel level, int cx, int cz, long now) {
		long key = ChunkPos.pack(cx, cz);
		int cached = areaFloors.get(key);
		if (cached != Integer.MAX_VALUE) {
			return cached;
		}
		cached = areaFloorThisCall.get(key);
		if (cached != Integer.MAX_VALUE) {
			return cached;
		}
		floorPostponed = false;
		int min = Integer.MAX_VALUE;
		for (int dx = -1; dx <= 1 && min != OPEN; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				int f = chunkFloor(level, cx + dx, cz + dz, now);
				if (f == OPEN) {
					min = OPEN;
					break;
				}
				min = Math.min(min, f);
			}
		}
		(floorPostponed ? areaFloorThisCall : areaFloors).put(key, min);
		return min;
	}

	private int chunkFloor(ClientLevel level, int cx, int cz, long now) {
		long key = ChunkPos.pack(cx, cz);
		long stamp = chunkStamp.get(key);
		boolean present = stamp != Long.MIN_VALUE;
		if (present && now - stamp < ENTRY_TTL_NANOS) {
			return chunkFloor.get(key);
		}
		if (recomputesThisCall >= MIN_RECOMPUTES_PER_CALL && System.nanoTime() > recomputeDeadline) {
			floorPostponed = true;
			// Out of budget this call: keep a stale value if there is one, otherwise stay open.
			return present ? chunkFloor.get(key) : OPEN;
		}
		recomputesThisCall++;
		int floor = computeChunkFloor(level, cx, cz);
		if (present && chunkFloor.get(key) != floor) {
			forgetAreasAround(cx, cz);
		}
		chunkFloor.put(key, floor);
		chunkStamp.put(key, now);
		return floor;
	}

	private int computeChunkFloor(ClientLevel level, int cx, int cz) {
		LevelChunk chunk = level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
		if (chunk == null || chunk instanceof EmptyLevelChunk) {
			return OPEN;
		}
		int minY = level.getMinY();
		int baseX = cx << 4;
		int baseZ = cz << 4;
		int floor = Integer.MAX_VALUE;
		for (int lx = 0; lx < 16; lx++) {
			for (int lz = 0; lz < 16; lz++) {
				// Top block that blocks motion (fluids included), then look through glass, leaves, ice and fluids.
				int y = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, lx, lz);
				int limit = y - MAX_SCAN_DEPTH;
				while (true) {
					if (y < minY) {
						// Nothing solid in this column (void, open shaft to the bottom).
						return OPEN;
					}
					BlockState state = chunk.getBlockState(scratch.set(baseX + lx, y, baseZ + lz));
					if (!state.isAir() && state.canOcclude() && state.getFluidState().isEmpty()) {
						break;
					}
					if (--y < limit) {
						return OPEN;
					}
				}
				if (y < floor) {
					floor = y;
				}
			}
		}
		return floor;
	}

	private static void trimTo(List<?> list, int size) {
		while (list.size() > size) {
			list.remove(list.size() - 1);
		}
	}
}
