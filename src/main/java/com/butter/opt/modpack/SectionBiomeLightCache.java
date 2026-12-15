package com.butter.opt.modpack;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.metrics.ButterDiagnostics;
import com.butter.opt.chunk.mesh.ButterSectionSlice;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Spatial per-section cache for biome color tint sampling and 18x18x18 smooth-lighting
 * neighbor lookups during {@code RenderSectionRegion} meshing.
 */
public final class SectionBiomeLightCache {
	private static final int REGION_XZ_SIZE = 48; // 3x3 sections around center
	private static final int TINT_UNSET = Integer.MIN_VALUE;
	private static final int FAST_RESOLVER_SLOTS = 4;

	private static final int LIGHT_BOX_SIZE = 18; // 16 + 1 border on each side for AO/smooth lighting
	private static final int LIGHT_LAYER_STRIDE = LIGHT_BOX_SIZE * LIGHT_BOX_SIZE * LIGHT_BOX_SIZE;
	private static final byte LIGHT_UNSET = -1;
	private static final ThreadLocal<ThreadBlockSlice> THREAD_SLICE = ThreadLocal.withInitial(ThreadBlockSlice::new);

	private final int minRegionBlockX;
	private final int minRegionBlockZ;
	private final int minLightBlockX;
	private final int minLightBlockY;
	private final int minLightBlockZ;

	private final ColorResolver[] fastResolvers = new ColorResolver[FAST_RESOLVER_SLOTS];
	private final int[][] fastTables = new int[FAST_RESOLVER_SLOTS][];
	private volatile int fastCount = 0;

	private final Map<ColorResolver, int[]> tintCache = new IdentityHashMap<>(4);
	private final byte[] lightCache = new byte[2 * LIGHT_LAYER_STRIDE];

	public SectionBiomeLightCache(int minSectionX, int minSectionY, int minSectionZ) {
		this.minRegionBlockX = minSectionX << 4;
		this.minRegionBlockZ = minSectionZ << 4;
		this.minLightBlockX = ((minSectionX + 1) << 4) - 1;
		this.minLightBlockY = ((minSectionY + 1) << 4) - 1;
		this.minLightBlockZ = ((minSectionZ + 1) << 4) - 1;
		Arrays.fill(this.lightCache, LIGHT_UNSET);
	}

	public static boolean isEnabled() {
		ButterConfig config = ButterConfigManager.get();
		return config.general.modEnabled
			&& config.modpackEntities.modpackAutoCompat
			&& config.modpackEntities.cacheSectionBiomeLightBlend;
	}

	/**
	 * Looks up a cached biome tint sample for {@code (pos.getX(), pos.getZ())} and {@code resolver}.
	 *
	 * @return cached ARGB color or {@link Integer#MIN_VALUE} on cache miss or out-of-bounds.
	 */
	public int getCachedTint(BlockPos pos, ColorResolver resolver) {
		if (pos == null) {
			return TINT_UNSET;
		}
		return getCachedTint(pos.getX(), pos.getZ(), resolver);
	}

	public int getCachedTint(int x, int z, ColorResolver resolver) {
		if (resolver == null) {
			return TINT_UNSET;
		}
		int lx = x - minRegionBlockX;
		int lz = z - minRegionBlockZ;
		if (lx < 0 || lx >= REGION_XZ_SIZE || lz < 0 || lz >= REGION_XZ_SIZE) {
			return TINT_UNSET;
		}
		int count = fastCount;
		for (int i = 0; i < count; i++) {
			if (fastResolvers[i] == resolver) {
				int[] table = fastTables[i];
				return table != null ? table[lx * REGION_XZ_SIZE + lz] : TINT_UNSET;
			}
		}
		int[] table;
		synchronized (tintCache) {
			table = tintCache.get(resolver);
		}
		if (table == null) {
			return TINT_UNSET;
		}
		return table[lx * REGION_XZ_SIZE + lz];
	}

	public void putCachedTint(BlockPos pos, ColorResolver resolver, int color) {
		if (pos == null) {
			return;
		}
		putCachedTint(pos.getX(), pos.getZ(), resolver, color);
	}

	public void putCachedTint(int x, int z, ColorResolver resolver, int color) {
		if (resolver == null || color == TINT_UNSET) {
			return;
		}
		int lx = x - minRegionBlockX;
		int lz = z - minRegionBlockZ;
		if (lx < 0 || lx >= REGION_XZ_SIZE || lz < 0 || lz >= REGION_XZ_SIZE) {
			return;
		}
		int[] table = null;
		int count = fastCount;
		for (int i = 0; i < count; i++) {
			if (fastResolvers[i] == resolver) {
				table = fastTables[i];
				break;
			}
		}
		if (table == null) {
			synchronized (tintCache) {
				table = tintCache.get(resolver);
				if (table == null) {
					table = new int[REGION_XZ_SIZE * REGION_XZ_SIZE];
					Arrays.fill(table, TINT_UNSET);
					tintCache.put(resolver, table);
					if (fastCount < FAST_RESOLVER_SLOTS) {
						int slot = fastCount;
						fastTables[slot] = table;
						fastResolvers[slot] = resolver;
						fastCount = slot + 1;
					}
				}
			}
		}
		table[lx * REGION_XZ_SIZE + lz] = color;
	}

	/**
	 * Looks up a cached light value for {@code (layer, pos)} within the 18x18x18 meshing neighborhood.
	 *
	 * @return light level {@code 0..15} or {@code -1} on miss/out-of-bounds.
	 */
	public int getCachedLight(LightLayer layer, BlockPos pos) {
		int idx = lightIndex(layer, pos);
		if (idx < 0) {
			return -1;
		}
		byte val = lightCache[idx];
		return val == LIGHT_UNSET ? -1 : (val & 0xFF);
	}

	public void putCachedLight(LightLayer layer, BlockPos pos, int value) {
		int idx = lightIndex(layer, pos);
		if (idx >= 0 && value >= 0 && value <= 15) {
			lightCache[idx] = (byte) value;
		}
	}

	private int lightIndex(LightLayer layer, BlockPos pos) {
		if (layer == null || pos == null) {
			return -1;
		}
		int lx = pos.getX() - minLightBlockX;
		int ly = pos.getY() - minLightBlockY;
		int lz = pos.getZ() - minLightBlockZ;
		if (lx < 0 || lx >= LIGHT_BOX_SIZE
			|| ly < 0 || ly >= LIGHT_BOX_SIZE
			|| lz < 0 || lz >= LIGHT_BOX_SIZE) {
			return -1;
		}
		int layerOffset = (layer == LightLayer.SKY ? 0 : LIGHT_LAYER_STRIDE);
		return layerOffset + (ly * LIGHT_BOX_SIZE + lz) * LIGHT_BOX_SIZE + lx;
	}

	public static boolean isThreadSliceActive() {
		return THREAD_SLICE.get().active;
	}

	public static void bindSectionSlice(ButterSectionSlice boundSlice) {
		ThreadBlockSlice slice = THREAD_SLICE.get();
		if (boundSlice == null || !isEnabled()) {
			slice.boundSlice = null;
			return;
		}
		slice.boundSlice = boundSlice;
		slice.minX = boundSlice.getMinBoxX();
		slice.minY = boundSlice.getMinBoxY();
		slice.minZ = boundSlice.getMinBoxZ();
		slice.localHits = 0;
		slice.active = true;
	}

	public static void beginThreadSlice(SectionPos sectionPos) {
		if (sectionPos == null || !isEnabled()) {
			return;
		}
		ThreadBlockSlice slice = THREAD_SLICE.get();
		slice.reset(
			(sectionPos.getX() << 4) - 1,
			(sectionPos.getY() << 4) - 1,
			(sectionPos.getZ() << 4) - 1
		);
	}

	public static void endThreadSlice() {
		ThreadBlockSlice slice = THREAD_SLICE.get();
		if (slice.active) {
			if (slice.localHits > 0) {
				ButterDiagnostics.getInstance().recordContiguousBlockStateHits(slice.localHits);
				slice.localHits = 0;
			}
			slice.clear();
		}
	}

	public static ButterSectionSlice getActiveThreadSlice() {
		ThreadBlockSlice slice = THREAD_SLICE.get();
		return slice.active ? slice.boundSlice : null;
	}

	public static void recordThreadSliceHit() {
		THREAD_SLICE.get().localHits++;
	}

	public BlockState getCachedBlockState(BlockPos pos) {
		if (pos == null) {
			return null;
		}
		ThreadBlockSlice slice = THREAD_SLICE.get();
		if (!slice.active
			|| slice.minX != minLightBlockX
			|| slice.minY != minLightBlockY
			|| slice.minZ != minLightBlockZ) {
			return null;
		}
		if (slice.boundSlice != null) {
			int idx = slice.boundSlice.index(pos.getX(), pos.getY(), pos.getZ());
			if (idx < 0) {
				return null;
			}
			BlockState state = slice.boundSlice.blockStates[idx];
			if (state != null) {
				slice.localHits++;
			}
			return state;
		}
		int idx = slice.index(pos.getX(), pos.getY(), pos.getZ());
		if (idx < 0) {
			return null;
		}
		BlockState state = slice.states[idx];
		if (state != null) {
			slice.localHits++;
		}
		return state;
	}

	public void putCachedBlockState(BlockPos pos, BlockState state) {
		if (pos == null || state == null) {
			return;
		}
		ThreadBlockSlice slice = THREAD_SLICE.get();
		if (!slice.active
			|| slice.boundSlice != null
			|| slice.minX != minLightBlockX
			|| slice.minY != minLightBlockY
			|| slice.minZ != minLightBlockZ) {
			return;
		}
		int idx = slice.index(pos.getX(), pos.getY(), pos.getZ());
		if (idx >= 0) {
			slice.states[idx] = state;
		}
	}

	private static final class ThreadBlockSlice {
		private final BlockState[] states = new BlockState[LIGHT_LAYER_STRIDE];
		private ButterSectionSlice boundSlice = null;
		private int minX;
		private int minY;
		private int minZ;
		private boolean active = false;
		private int localHits = 0;

		private void reset(int minX, int minY, int minZ) {
			this.boundSlice = null;
			this.minX = minX;
			this.minY = minY;
			this.minZ = minZ;
			Arrays.fill(this.states, null);
			this.localHits = 0;
			this.active = true;
		}

		private void clear() {
			this.active = false;
			this.boundSlice = null;
			this.localHits = 0;
			Arrays.fill(this.states, null);
		}

		private int index(int x, int y, int z) {
			int lx = x - minX;
			int ly = y - minY;
			int lz = z - minZ;
			if (lx < 0 || lx >= LIGHT_BOX_SIZE || ly < 0 || ly >= LIGHT_BOX_SIZE || lz < 0 || lz >= LIGHT_BOX_SIZE) {
				return -1;
			}
			return (ly * LIGHT_BOX_SIZE + lz) * LIGHT_BOX_SIZE + lx;
		}
	}
}
