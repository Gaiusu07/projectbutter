package com.butter.opt.chunk;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.opt.chunk.mesh.ButterSectionSlice;
import com.mojang.blaze3d.vertex.QuadInstance;
import net.minecraft.client.renderer.block.BlockModelLighter;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3fc;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-local flat primitive fast path for Ambient Occlusion and smooth-lighting
 * over {@link ButterSectionSlice}'s {@code 18 x 18 x 18 = 5832} contiguous block/light arrays.
 * <p>
 * Computes cubic flat and 4-corner smooth AO lighting directly from primitive arrays with
 * zero {@code BlockPos} boxing or hash-map probes, while safely delegating non-cubic partial
 * faces to {@link BlockModelLighter} backed by {@link ButterSectionSlice}.
 */
public final class PrimitiveCubeAoMesher {
	private static final int BOX_SIZE = ButterSectionSlice.BOX_SIZE;
	private static final int BOX_PLANE = ButterSectionSlice.BOX_PLANE;
	private static final int BOX_VOLUME = ButterSectionSlice.BOX_VOLUME;
	public static final int LIGHT_UNSET = Integer.MIN_VALUE;
	public static final float SHADE_UNSET = -1.0f;

	// Corner directions and vertex remaps matching BlockModelLighter$AdjacencyInfo / AmbientVertexRemap.
	private static final Direction[][] CORNER_DIRS = {
		{Direction.WEST, Direction.EAST, Direction.NORTH, Direction.SOUTH}, // DOWN (0)
		{Direction.EAST, Direction.WEST, Direction.NORTH, Direction.SOUTH}, // UP (1)
		{Direction.UP, Direction.DOWN, Direction.EAST, Direction.WEST},    // NORTH (2)
		{Direction.WEST, Direction.EAST, Direction.DOWN, Direction.UP},    // SOUTH (3)
		{Direction.UP, Direction.DOWN, Direction.NORTH, Direction.SOUTH},  // WEST (4)
		{Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH}   // EAST (5)
	};

	private static final int[][] VERTEX_REMAP = {
		{0, 1, 2, 3}, // DOWN (0)
		{2, 3, 0, 1}, // UP (1)
		{3, 0, 1, 2}, // NORTH (2)
		{0, 1, 2, 3}, // SOUTH (3)
		{3, 0, 1, 2}, // WEST (4)
		{1, 2, 3, 0}  // EAST (5)
	};

	private static final PrimitiveCubeAoMesher INSTANCE = new PrimitiveCubeAoMesher();

	private final ThreadLocal<SectionPrimitiveCache> threadCache =
		ThreadLocal.withInitial(SectionPrimitiveCache::new);
	private final AtomicBoolean fallbackTripped = new AtomicBoolean(false);
	private final AtomicLong totalCacheHits = new AtomicLong(0L);

	private PrimitiveCubeAoMesher() {
		ButterConfigManager.addListener(ignored -> fallbackTripped.set(false));
	}

	public static PrimitiveCubeAoMesher getInstance() {
		return INSTANCE;
	}

	public boolean isEnabled() {
		if (fallbackTripped.get()) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		return config.general.modEnabled
			&& config.vulkanChunk.vulkanPipelineEnabled
			&& config.vulkanChunk.fastPrimitiveCubeMesher;
	}

	public static boolean isSimpleOpaqueCube(BlockState state) {
		return state != null
			&& state.isSolidRender()
			&& state.canOcclude()
			&& !state.hasBlockEntity()
			&& state.getFluidState().isEmpty();
	}

	public void beginSection(SectionPos sectionPos) {
		if (sectionPos == null || !isEnabled()) {
			return;
		}
		try {
			SectionPrimitiveCache cache = threadCache.get();
			cache.reset(
				(sectionPos.getX() << 4) - 1,
				(sectionPos.getY() << 4) - 1,
				(sectionPos.getZ() << 4) - 1
			);
		} catch (Throwable t) {
			tripFallback("beginSection", t);
		}
	}

	public void endSection() {
		try {
			SectionPrimitiveCache cache = threadCache.get();
			if (cache.localHits > 0) {
				totalCacheHits.addAndGet(cache.localHits);
				cache.localHits = 0;
			}
			cache.active = false;
		} catch (Throwable t) {
			tripFallback("endSection", t);
		}
	}

	public boolean usesFastAo(ButterSectionSlice slice, BakedQuad quad) {
		if (slice == null || !slice.isPopulated() || fallbackTripped.get() || quad == null) {
			return false;
		}
		Direction dir = quad.direction();
		if (dir == null) {
			dir = Direction.UP;
		}
		return isOuterFullCubeFace(quad, dir);
	}

	/**
	 * Computes flat or 4-corner smooth Ambient Occlusion lighting directly on {@link ButterSectionSlice}
	 * flat arrays for standard outer-cube quads, falling back cleanly to {@code fallbackLighter} on
	 * partial/non-cubic faces.
	 *
	 * @param side the side the model hides this quad on (its cull face), or -1; flat light is taken from there
	 */
	public void computeQuadLighting(
		ButterSectionSlice slice,
		BlockPos blockPos,
		int centerIdx,
		BlockState state,
		BakedQuad quad,
		int side,
		boolean useAmbientOcclusion,
		BlockModelLighter fallbackLighter,
		QuadInstance out
	) {
		Direction dir = quad.direction();
		if (dir == null) {
			dir = Direction.UP;
		}
		boolean flatSide = side >= 0 && !useAmbientOcclusion;
		if (slice == null || !slice.isPopulated() || fallbackTripped.get() || !flatSide && !isOuterFullCubeFace(quad, dir)) {
			if (useAmbientOcclusion) {
				fallbackLighter.prepareQuadAmbientOcclusion(slice, state, blockPos, quad, out);
			} else {
				fallbackLighter.prepareQuadFlat(slice, state, blockPos, -1, quad, out);
			}
			return;
		}

		Direction shadeOverride = quad.materialInfo().shadeDirectionOverride();
		CardinalLighting lighting = slice.cardinalLighting();
		float dirBright = lighting.byFace(shadeOverride != null ? shadeOverride : dir);
		int dirOrd = dir.ordinal();

		if (!useAmbientOcclusion) {
			int anchorIdx = centerIdx + ButterSectionSlice.NEIGHBOR_STRIDES[flatSide ? side : dirOrd];
			out.setLightCoords(slice.getFaceLightAtIndex(anchorIdx, state));
			out.setColor(ARGB.gray(dirBright));
			threadCache.get().localHits++;
			return;
		}

		// Standard full-face Ambient Occlusion over contiguous 18x18x18 arrays
		int wx = blockPos.getX() + dir.getStepX();
		int wy = blockPos.getY() + dir.getStepY();
		int wz = blockPos.getZ() + dir.getStepZ();
		int anchorIdx = centerIdx + ButterSectionSlice.NEIGHBOR_STRIDES[dirOrd];

		int anchorLight = slice.getPackedLightAtIndex(anchorIdx);
		float anchorShade = slice.getShadeBrightnessAtIndex(anchorIdx);

		Direction[] corners = CORNER_DIRS[dirOrd];
		SectionPrimitiveCache cache = threadCache.get();
		BlockPos.MutableBlockPos probe = cache.probePos;

		int l0 = getLight(slice, probe, wx + corners[0].getStepX(), wy + corners[0].getStepY(), wz + corners[0].getStepZ());
		float b0 = getShade(slice, probe, wx + corners[0].getStepX(), wy + corners[0].getStepY(), wz + corners[0].getStepZ());
		int l1 = getLight(slice, probe, wx + corners[1].getStepX(), wy + corners[1].getStepY(), wz + corners[1].getStepZ());
		float b1 = getShade(slice, probe, wx + corners[1].getStepX(), wy + corners[1].getStepY(), wz + corners[1].getStepZ());
		int l2 = getLight(slice, probe, wx + corners[2].getStepX(), wy + corners[2].getStepY(), wz + corners[2].getStepZ());
		float b2 = getShade(slice, probe, wx + corners[2].getStepX(), wy + corners[2].getStepY(), wz + corners[2].getStepZ());
		int l3 = getLight(slice, probe, wx + corners[3].getStepX(), wy + corners[3].getStepY(), wz + corners[3].getStepZ());
		float b3 = getShade(slice, probe, wx + corners[3].getStepX(), wy + corners[3].getStepY(), wz + corners[3].getStepZ());

		boolean p0 = isLightPermeable(slice, probe, wx + corners[0].getStepX() + dir.getStepX(), wy + corners[0].getStepY() + dir.getStepY(), wz + corners[0].getStepZ() + dir.getStepZ());
		boolean p1 = isLightPermeable(slice, probe, wx + corners[1].getStepX() + dir.getStepX(), wy + corners[1].getStepY() + dir.getStepY(), wz + corners[1].getStepZ() + dir.getStepZ());
		boolean p2 = isLightPermeable(slice, probe, wx + corners[2].getStepX() + dir.getStepX(), wy + corners[2].getStepY() + dir.getStepY(), wz + corners[2].getStepZ() + dir.getStepZ());
		boolean p3 = isLightPermeable(slice, probe, wx + corners[3].getStepX() + dir.getStepX(), wy + corners[3].getStepY() + dir.getStepY(), wz + corners[3].getStepZ() + dir.getStepZ());

		float d02b;
		int d02l;
		if (p2 || p0) {
			int dx = wx + corners[0].getStepX() + corners[2].getStepX();
			int dy = wy + corners[0].getStepY() + corners[2].getStepY();
			int dz = wz + corners[0].getStepZ() + corners[2].getStepZ();
			d02b = getShade(slice, probe, dx, dy, dz);
			d02l = getLight(slice, probe, dx, dy, dz);
		} else {
			d02b = b0;
			d02l = l0;
		}

		float d03b;
		int d03l;
		if (p3 || p0) {
			int dx = wx + corners[0].getStepX() + corners[3].getStepX();
			int dy = wy + corners[0].getStepY() + corners[3].getStepY();
			int dz = wz + corners[0].getStepZ() + corners[3].getStepZ();
			d03b = getShade(slice, probe, dx, dy, dz);
			d03l = getLight(slice, probe, dx, dy, dz);
		} else {
			d03b = b0;
			d03l = l0;
		}

		float d12b;
		int d12l;
		if (p2 || p1) {
			int dx = wx + corners[1].getStepX() + corners[2].getStepX();
			int dy = wy + corners[1].getStepY() + corners[2].getStepY();
			int dz = wz + corners[1].getStepZ() + corners[2].getStepZ();
			d12b = getShade(slice, probe, dx, dy, dz);
			d12l = getLight(slice, probe, dx, dy, dz);
		} else {
			d12b = b1;
			d12l = l1;
		}

		float d13b;
		int d13l;
		if (p3 || p1) {
			int dx = wx + corners[1].getStepX() + corners[3].getStepX();
			int dy = wy + corners[1].getStepY() + corners[3].getStepY();
			int dz = wz + corners[1].getStepZ() + corners[3].getStepZ();
			d13b = getShade(slice, probe, dx, dy, dz);
			d13l = getLight(slice, probe, dx, dy, dz);
		} else {
			d13b = b1;
			d13l = l1;
		}

		float ao0 = (b3 + b0 + d03b + anchorShade) * 0.25f;
		float ao1 = (b2 + b0 + d02b + anchorShade) * 0.25f;
		float ao2 = (b2 + b1 + d12b + anchorShade) * 0.25f;
		float ao3 = (b3 + b1 + d13b + anchorShade) * 0.25f;

		int lm0 = LightCoordsUtil.smoothBlend(l3, l0, d03l, anchorLight);
		int lm1 = LightCoordsUtil.smoothBlend(l2, l0, d02l, anchorLight);
		int lm2 = LightCoordsUtil.smoothBlend(l2, l1, d12l, anchorLight);
		int lm3 = LightCoordsUtil.smoothBlend(l3, l1, d13l, anchorLight);

		int[] remap = VERTEX_REMAP[dirOrd];
		out.setLightCoords(remap[0], lm0);
		out.setLightCoords(remap[1], lm1);
		out.setLightCoords(remap[2], lm2);
		out.setLightCoords(remap[3], lm3);

		out.setColor(remap[0], ARGB.gray(ao0));
		out.setColor(remap[1], ARGB.gray(ao1));
		out.setColor(remap[2], ARGB.gray(ao2));
		out.setColor(remap[3], ARGB.gray(ao3));
		out.scaleColor(dirBright);

		cache.localHits++;
	}

	private static boolean isOuterFullCubeFace(BakedQuad quad, Direction dir) {
		float minX = Float.POSITIVE_INFINITY;
		float maxX = Float.NEGATIVE_INFINITY;
		float minY = Float.POSITIVE_INFINITY;
		float maxY = Float.NEGATIVE_INFINITY;
		float minZ = Float.POSITIVE_INFINITY;
		float maxZ = Float.NEGATIVE_INFINITY;

		for (int i = 0; i < 4; i++) {
			Vector3fc p = quad.position(i);
			float x = p.x();
			float y = p.y();
			float z = p.z();
			if (x < minX) minX = x;
			if (x > maxX) maxX = x;
			if (y < minY) minY = y;
			if (y > maxY) maxY = y;
			if (z < minZ) minZ = z;
			if (z > maxZ) maxZ = z;
		}

		return switch (dir) {
			case DOWN -> minY <= 1.0e-4f && maxY <= 1.0e-4f && (maxX - minX) >= 0.999f && (maxZ - minZ) >= 0.999f;
			case UP -> minY >= 0.9999f && maxY >= 0.9999f && (maxX - minX) >= 0.999f && (maxZ - minZ) >= 0.999f;
			case NORTH -> minZ <= 1.0e-4f && maxZ <= 1.0e-4f && (maxX - minX) >= 0.999f && (maxY - minY) >= 0.999f;
			case SOUTH -> minZ >= 0.9999f && maxZ >= 0.9999f && (maxX - minX) >= 0.999f && (maxY - minY) >= 0.999f;
			case WEST -> minX <= 1.0e-4f && maxX <= 1.0e-4f && (maxZ - minZ) >= 0.999f && (maxY - minY) >= 0.999f;
			case EAST -> minX >= 0.9999f && maxX >= 0.9999f && (maxZ - minZ) >= 0.999f && (maxY - minY) >= 0.999f;
		};
	}

	private static int getLight(ButterSectionSlice slice, BlockPos.MutableBlockPos probe, int wx, int wy, int wz) {
		int idx = slice.index(wx, wy, wz);
		if (idx >= 0) {
			return slice.getPackedLightAtIndex(idx);
		}
		probe.set(wx, wy, wz);
		return LightCoordsUtil.getLightCoords(
			LightCoordsUtil.BrightnessGetter.DEFAULT,
			slice,
			slice.getBlockState(probe),
			probe
		);
	}

	private static float getShade(ButterSectionSlice slice, BlockPos.MutableBlockPos probe, int wx, int wy, int wz) {
		int idx = slice.index(wx, wy, wz);
		if (idx >= 0) {
			return slice.getShadeBrightnessAtIndex(idx);
		}
		probe.set(wx, wy, wz);
		BlockState state = slice.getBlockState(probe);
		return state != null ? state.getShadeBrightness(slice, probe) : 1.0f;
	}

	private static boolean isLightPermeable(
		ButterSectionSlice slice,
		BlockPos.MutableBlockPos probe,
		int wx,
		int wy,
		int wz
	) {
		int idx = slice.index(wx, wy, wz);
		if (idx >= 0) {
			BlockState s = slice.blockStates[idx];
			return s == null || s.isLightPermeable();
		}
		probe.set(wx, wy, wz);
		BlockState s = slice.getBlockState(probe);
		return s == null || s.isLightPermeable();
	}

	public int getCachedLightCoords(BlockState state, BlockPos pos) {
		if (pos == null || fallbackTripped.get() || !isSimpleOpaqueCube(state) || state.getLightEmission() != 0) {
			return LIGHT_UNSET;
		}
		try {
			SectionPrimitiveCache cache = threadCache.get();
			if (!cache.active) {
				return LIGHT_UNSET;
			}
			int idx = cache.index(pos.getX(), pos.getY(), pos.getZ());
			if (idx < 0) {
				return LIGHT_UNSET;
			}
			int val = cache.lightCoords[idx];
			if (val != LIGHT_UNSET) {
				cache.localHits++;
			}
			return val;
		} catch (Throwable t) {
			tripFallback("getCachedLightCoords", t);
			return LIGHT_UNSET;
		}
	}

	public void putCachedLightCoords(BlockState state, BlockPos pos, int light) {
		// The light a glowing block sees includes its own, so it is no use to the blocks around it.
		if (pos == null || light == LIGHT_UNSET || fallbackTripped.get() || !isSimpleOpaqueCube(state) || state.getLightEmission() != 0) {
			return;
		}
		try {
			SectionPrimitiveCache cache = threadCache.get();
			if (!cache.active) {
				return;
			}
			int idx = cache.index(pos.getX(), pos.getY(), pos.getZ());
			if (idx >= 0) {
				cache.lightCoords[idx] = light;
			}
		} catch (Throwable t) {
			tripFallback("putCachedLightCoords", t);
		}
	}

	public int getCachedFluidLightCoords(BlockPos pos) {
		if (pos == null || fallbackTripped.get()) {
			return LIGHT_UNSET;
		}
		try {
			SectionPrimitiveCache cache = threadCache.get();
			if (!cache.active || !cache.fluidInitialized) {
				return LIGHT_UNSET;
			}
			int idx = cache.index(pos.getX(), pos.getY(), pos.getZ());
			if (idx < 0) {
				return LIGHT_UNSET;
			}
			int val = cache.fluidLightCoords[idx];
			if (val != LIGHT_UNSET) {
				cache.localHits++;
			}
			return val;
		} catch (Throwable t) {
			tripFallback("getCachedFluidLightCoords", t);
			return LIGHT_UNSET;
		}
	}

	public void putCachedFluidLightCoords(BlockPos pos, int light) {
		if (pos == null || light == LIGHT_UNSET || fallbackTripped.get()) {
			return;
		}
		try {
			SectionPrimitiveCache cache = threadCache.get();
			if (!cache.active) {
				return;
			}
			int idx = cache.index(pos.getX(), pos.getY(), pos.getZ());
			if (idx >= 0) {
				cache.ensureFluidInit();
				cache.fluidLightCoords[idx] = light;
			}
		} catch (Throwable t) {
			tripFallback("putCachedFluidLightCoords", t);
		}
	}

	public float getCachedShadeBrightness(BlockState state, BlockPos pos) {
		if (pos == null || fallbackTripped.get() || !isSimpleOpaqueCube(state)) {
			return SHADE_UNSET;
		}
		try {
			SectionPrimitiveCache cache = threadCache.get();
			if (!cache.active) {
				return SHADE_UNSET;
			}
			int idx = cache.index(pos.getX(), pos.getY(), pos.getZ());
			if (idx < 0) {
				return SHADE_UNSET;
			}
			float val = cache.shadeBrightness[idx];
			if (val >= 0.0f) {
				cache.localHits++;
			}
			return val;
		} catch (Throwable t) {
			tripFallback("getCachedShadeBrightness", t);
			return SHADE_UNSET;
		}
	}

	public void putCachedShadeBrightness(BlockState state, BlockPos pos, float shade) {
		if (pos == null || shade < 0.0f || !Float.isFinite(shade) || fallbackTripped.get() || !isSimpleOpaqueCube(state)) {
			return;
		}
		try {
			SectionPrimitiveCache cache = threadCache.get();
			if (!cache.active) {
				return;
			}
			int idx = cache.index(pos.getX(), pos.getY(), pos.getZ());
			if (idx >= 0) {
				cache.shadeBrightness[idx] = shade;
			}
		} catch (Throwable t) {
			tripFallback("putCachedShadeBrightness", t);
		}
	}

	public long getTotalCacheHits() {
		return totalCacheHits.get();
	}

	public void reset() {
		fallbackTripped.set(false);
		endSection();
	}

	public void tripFallback(String stage, Throwable error) {
		if (fallbackTripped.compareAndSet(false, true)) {
			com.butter.metrics.ButterDiagnostics.getInstance().recordFallback();
			ButterClientMod.LOGGER.warn(
				"[Butter] PrimitiveCubeAoMesher tripped safe fallback at {}: {}",
				stage,
				error != null ? error.getMessage() : "unknown error",
				error
			);
		}
	}

	private static final class SectionPrimitiveCache {
		private final BlockPos.MutableBlockPos probePos = new BlockPos.MutableBlockPos();
		private final int[] lightCoords = new int[BOX_VOLUME];
		private final int[] fluidLightCoords = new int[BOX_VOLUME];
		private final float[] shadeBrightness = new float[BOX_VOLUME];
		private int minBlockX;
		private int minBlockY;
		private int minBlockZ;
		private boolean active = false;
		private boolean fluidInitialized = false;
		private int localHits = 0;

		private void reset(int minX, int minY, int minZ) {
			this.minBlockX = minX;
			this.minBlockY = minY;
			this.minBlockZ = minZ;
			Arrays.fill(this.lightCoords, LIGHT_UNSET);
			Arrays.fill(this.shadeBrightness, SHADE_UNSET);
			this.fluidInitialized = false;
			this.localHits = 0;
			this.active = true;
		}

		private void ensureFluidInit() {
			if (!this.fluidInitialized) {
				Arrays.fill(this.fluidLightCoords, LIGHT_UNSET);
				this.fluidInitialized = true;
			}
		}

		private int index(int x, int y, int z) {
			int lx = x - minBlockX;
			int ly = y - minBlockY;
			int lz = z - minBlockZ;
			if (lx < 0 || lx >= BOX_SIZE || ly < 0 || ly >= BOX_SIZE || lz < 0 || lz >= BOX_SIZE) {
				return -1;
			}
			return ly * BOX_PLANE + lz * BOX_SIZE + lx;
		}
	}
}
