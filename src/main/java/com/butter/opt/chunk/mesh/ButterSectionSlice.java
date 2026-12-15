package com.butter.opt.chunk.mesh;

import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Thread-local contiguous {@code 18 x 18 x 18} (16^3 section + 1-block border in all 6
 * directions) flat snapshot of {@link BlockState}, {@link FluidState}, sky/block light levels,
 * smooth light coords, shade brightness, and 2D biome tint columns.
 * <p>
 * Worker-thread chunk compilation reads exclusively from these flat primitive arrays instead
 * of querying {@code ClientLevel} or allocating {@code BlockPos} keys per block/vertex.
 */
public final class ButterSectionSlice implements BlockAndTintGetter {
	public static final int BOX_SIZE = 18;
	public static final int BOX_PLANE = BOX_SIZE * BOX_SIZE; // 324 (XZ slice per Y)
	public static final int BOX_VOLUME = BOX_SIZE * BOX_SIZE * BOX_SIZE; // 5832

	public static final int STRIDE_X = 1;
	public static final int STRIDE_Z = BOX_SIZE;       // 18
	public static final int STRIDE_Y = BOX_PLANE;      // 324
	public static final int[] NEIGHBOR_STRIDES = new int[Direction.values().length];

	public static final int LIGHT_UNSET = Integer.MIN_VALUE;
	public static final float SHADE_UNSET = -1.0f;
	private static final byte LIGHT_BYTE_UNSET = -1;
	private static final int TINT_UNSET = Integer.MIN_VALUE;
	private static final int FAST_RESOLVER_SLOTS = 4;

	static {
		for (Direction dir : Direction.values()) {
			NEIGHBOR_STRIDES[dir.ordinal()] =
				dir.getStepY() * STRIDE_Y + dir.getStepZ() * STRIDE_Z + dir.getStepX() * STRIDE_X;
		}
	}

	public final BlockState[] blockStates = new BlockState[BOX_VOLUME];
	public final FluidState[] fluidStates = new FluidState[BOX_VOLUME];
	public final byte[] skyLight = new byte[BOX_VOLUME];
	public final byte[] blockLight = new byte[BOX_VOLUME];
	public final int[] packedLight = new int[BOX_VOLUME];
	public final float[] shadeBrightness = new float[BOX_VOLUME];

	private final ColorResolver[] fastResolvers = new ColorResolver[FAST_RESOLVER_SLOTS];
	private final int[][] fastTintTables = new int[FAST_RESOLVER_SLOTS][];
	private int fastResolverCount = 0;
	private final Map<ColorResolver, int[]> overflowTintTables = new IdentityHashMap<>(2);

	private final BlockPos.MutableBlockPos probePos = new BlockPos.MutableBlockPos();
	private final BlockState airDefault = Blocks.AIR.defaultBlockState();
	private final FluidState emptyFluidDefault = Fluids.EMPTY.defaultFluidState();

	private RenderSectionRegion sourceRegion;
	private LayerLightEventListener skyLayer;
	private LayerLightEventListener blockLayer;
	private CardinalLighting cardinalLighting = CardinalLighting.DEFAULT;
	private int sectionOriginX;
	private int sectionOriginY;
	private int sectionOriginZ;
	private int minBoxX;
	private int minBoxY;
	private int minBoxZ;
	private int worldMinY;
	private int worldHeight = 384;
	private boolean hasNonAirInterior = false;
	private boolean populated = false;

	public void populate(SectionPos sectionPos, RenderSectionRegion region) {
		this.sourceRegion = region;
		this.sectionOriginX = SectionPos.sectionToBlockCoord(sectionPos.getX());
		this.sectionOriginY = SectionPos.sectionToBlockCoord(sectionPos.getY());
		this.sectionOriginZ = SectionPos.sectionToBlockCoord(sectionPos.getZ());
		this.minBoxX = this.sectionOriginX - 1;
		this.minBoxY = this.sectionOriginY - 1;
		this.minBoxZ = this.sectionOriginZ - 1;

		this.cardinalLighting = region != null ? region.cardinalLighting() : CardinalLighting.DEFAULT;
		this.worldMinY = region != null ? region.getMinY() : -64;
		this.worldHeight = region != null ? region.getHeight() : 384;
		this.hasNonAirInterior = false;

		Arrays.fill(this.packedLight, LIGHT_UNSET);
		Arrays.fill(this.shadeBrightness, SHADE_UNSET);
		for (int i = 0; i < this.fastResolverCount; i++) {
			if (this.fastTintTables[i] != null) {
				Arrays.fill(this.fastTintTables[i], TINT_UNSET);
			}
			this.fastResolvers[i] = null;
		}
		this.fastResolverCount = 0;
		if (!this.overflowTintTables.isEmpty()) {
			this.overflowTintTables.clear();
		}

		if (region == null) {
			this.skyLayer = null;
			this.blockLayer = null;
			Arrays.fill(this.blockStates, airDefault);
			Arrays.fill(this.fluidStates, emptyFluidDefault);
			Arrays.fill(this.skyLight, (byte) 15);
			Arrays.fill(this.blockLight, (byte) 0);
			this.populated = true;
			return;
		}

		LevelLightEngine lightEngine = region.getLightEngine();
		this.skyLayer = lightEngine != null ? lightEngine.getLayerListener(LightLayer.SKY) : null;
		this.blockLayer = lightEngine != null ? lightEngine.getLayerListener(LightLayer.BLOCK) : null;
		Arrays.fill(this.skyLight, LIGHT_BYTE_UNSET);
		Arrays.fill(this.blockLight, LIGHT_BYTE_UNSET);

		BlockPos.MutableBlockPos pos = this.probePos;
		int idx = 0;
		for (int dy = 0; dy < BOX_SIZE; dy++) {
			int wy = minBoxY + dy;
			boolean interiorY = dy >= 1 && dy <= 16;
			for (int dz = 0; dz < BOX_SIZE; dz++) {
				int wz = minBoxZ + dz;
				boolean interiorYZ = interiorY && dz >= 1 && dz <= 16;
				for (int dx = 0; dx < BOX_SIZE; dx++) {
					int wx = minBoxX + dx;
					pos.set(wx, wy, wz);
					BlockState state = region.getBlockState(pos);
					if (state == null) {
						state = airDefault;
					}
					this.blockStates[idx] = state;
					this.fluidStates[idx] = state.getFluidState();
					if (interiorYZ && dx >= 1 && dx <= 16 && !state.isAir()) {
						this.hasNonAirInterior = true;
					}
					idx++;
				}
			}
		}
		this.populated = true;
	}

	public void clear() {
		this.populated = false;
		this.hasNonAirInterior = false;
		this.sourceRegion = null;
		this.skyLayer = null;
		this.blockLayer = null;
		Arrays.fill(this.blockStates, null);
		Arrays.fill(this.fluidStates, null);
	}

	public boolean hasNonAirInterior() {
		return hasNonAirInterior;
	}

	public boolean isPopulated() {
		return populated;
	}

	public int localIndex(int lx, int ly, int lz) {
		return (ly + 1) * BOX_PLANE + (lz + 1) * BOX_SIZE + (lx + 1);
	}

	public int index(int wx, int wy, int wz) {
		int lx = wx - minBoxX;
		int ly = wy - minBoxY;
		int lz = wz - minBoxZ;
		if ((lx | ly | lz) < 0 || lx >= BOX_SIZE || ly >= BOX_SIZE || lz >= BOX_SIZE) {
			return -1;
		}
		return ly * BOX_PLANE + lz * BOX_SIZE + lx;
	}

	public BlockState getBlockStateAtIndex(int idx) {
		return blockStates[idx];
	}

	public int getSkyLightAtIndex(int idx) {
		byte cached = skyLight[idx];
		if (cached != LIGHT_BYTE_UNSET) {
			return cached & 0xFF;
		}
		int value = 0;
		if (skyLayer != null) {
			int wx = minBoxX + (idx % BOX_SIZE);
			int wz = minBoxZ + ((idx / BOX_SIZE) % BOX_SIZE);
			int wy = minBoxY + (idx / BOX_PLANE);
			probePos.set(wx, wy, wz);
			value = skyLayer.getLightValue(probePos);
		}
		skyLight[idx] = (byte) value;
		return value;
	}

	public int getBlockLightAtIndex(int idx) {
		byte cached = blockLight[idx];
		if (cached != LIGHT_BYTE_UNSET) {
			return cached & 0xFF;
		}
		int value = 0;
		if (blockLayer != null) {
			int wx = minBoxX + (idx % BOX_SIZE);
			int wz = minBoxZ + ((idx / BOX_SIZE) % BOX_SIZE);
			int wy = minBoxY + (idx / BOX_PLANE);
			probePos.set(wx, wy, wz);
			value = blockLayer.getLightValue(probePos);
		}
		blockLight[idx] = (byte) value;
		return value;
	}

	public int getPackedLightAtIndex(int idx) {
		int cached = packedLight[idx];
		if (cached != LIGHT_UNSET) {
			return cached;
		}
		BlockState state = blockStates[idx];
		if (state != null && state.emissiveRendering()) {
			packedLight[idx] = LightCoordsUtil.FULL_BRIGHT;
			return LightCoordsUtil.FULL_BRIGHT;
		}
		int sky = getSkyLightAtIndex(idx);
		int blk = getBlockLightAtIndex(idx);
		int emission = state != null ? state.getLightEmission() : 0;
		if (emission > blk) {
			blk = emission;
		}
		int packed = LightCoordsUtil.pack(blk, sky);
		packedLight[idx] = packed;
		return packed;
	}

	public float getShadeBrightnessAtIndex(int idx) {
		float cached = shadeBrightness[idx];
		if (cached >= 0.0f) {
			return cached;
		}
		BlockState state = blockStates[idx];
		int wx = minBoxX + (idx % BOX_SIZE);
		int wz = minBoxZ + ((idx / BOX_SIZE) % BOX_SIZE);
		int wy = minBoxY + (idx / BOX_PLANE);
		probePos.set(wx, wy, wz);
		float shade = state != null ? state.getShadeBrightness(this, probePos) : 1.0f;
		shadeBrightness[idx] = shade;
		return shade;
	}

	public int getMinBoxX() {
		return minBoxX;
	}

	public int getMinBoxY() {
		return minBoxY;
	}

	public int getMinBoxZ() {
		return minBoxZ;
	}

	@Override
	public BlockState getBlockState(BlockPos pos) {
		if (pos == null) {
			return airDefault;
		}
		int idx = index(pos.getX(), pos.getY(), pos.getZ());
		if (idx >= 0) {
			return blockStates[idx];
		}
		return sourceRegion != null ? sourceRegion.getBlockState(pos) : airDefault;
	}

	@Override
	public FluidState getFluidState(BlockPos pos) {
		if (pos == null) {
			return emptyFluidDefault;
		}
		int idx = index(pos.getX(), pos.getY(), pos.getZ());
		if (idx >= 0) {
			return fluidStates[idx];
		}
		return sourceRegion != null ? sourceRegion.getFluidState(pos) : emptyFluidDefault;
	}

	@Override
	public CardinalLighting cardinalLighting() {
		return cardinalLighting;
	}

	@Override
	public int getBrightness(LightLayer layer, BlockPos pos) {
		if (layer == null || pos == null) {
			return 0;
		}
		int idx = index(pos.getX(), pos.getY(), pos.getZ());
		if (idx >= 0) {
			return layer == LightLayer.SKY ? getSkyLightAtIndex(idx) : getBlockLightAtIndex(idx);
		}
		return BlockAndTintGetter.super.getBrightness(layer, pos);
	}

	@Override
	public int getBlockTint(BlockPos pos, ColorResolver resolver) {
		if (pos == null || resolver == null) {
			return -1;
		}
		int lx = pos.getX() - minBoxX;
		int lz = pos.getZ() - minBoxZ;
		if (lx < 0 || lx >= BOX_SIZE || lz < 0 || lz >= BOX_SIZE) {
			return sourceRegion != null ? sourceRegion.getBlockTint(pos, resolver) : -1;
		}
		int colIdx = lx * BOX_SIZE + lz;
		int[] table = findOrCreateTintTable(resolver);
		int cached = table[colIdx];
		if (cached != TINT_UNSET) {
			return cached;
		}
		int computed = sourceRegion != null ? sourceRegion.getBlockTint(pos, resolver) : -1;
		if (computed != TINT_UNSET) {
			table[colIdx] = computed;
		}
		return computed;
	}

	private int[] findOrCreateTintTable(ColorResolver resolver) {
		for (int i = 0; i < fastResolverCount; i++) {
			if (fastResolvers[i] == resolver) {
				return fastTintTables[i];
			}
		}
		if (fastResolverCount < FAST_RESOLVER_SLOTS) {
			int slot = fastResolverCount++;
			int[] table = fastTintTables[slot];
			if (table == null) {
				table = new int[BOX_PLANE];
				fastTintTables[slot] = table;
			}
			Arrays.fill(table, TINT_UNSET);
			fastResolvers[slot] = resolver;
			return table;
		}
		int[] overflow = overflowTintTables.get(resolver);
		if (overflow == null) {
			overflow = new int[BOX_PLANE];
			Arrays.fill(overflow, TINT_UNSET);
			overflowTintTables.put(resolver, overflow);
		}
		return overflow;
	}

	@Override
	public LevelLightEngine getLightEngine() {
		return sourceRegion != null ? sourceRegion.getLightEngine() : null;
	}

	@Override
	public BlockEntity getBlockEntity(BlockPos pos) {
		return (sourceRegion != null && pos != null) ? sourceRegion.getBlockEntity(pos) : null;
	}

	@Override
	public int getMinY() {
		return worldMinY;
	}

	@Override
	public int getHeight() {
		return worldHeight;
	}
}
