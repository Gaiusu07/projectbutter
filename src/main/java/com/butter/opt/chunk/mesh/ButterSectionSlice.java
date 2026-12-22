package com.butter.opt.chunk.mesh;

import com.butter.opt.chunk.cache.SliceReads;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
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

	/** Blocks up to two away from the section may be read; further than that is not tracked. */
	private static final int OUTER_SIZE = 20;
	private static final int LIGHT_WORDS = (BOX_VOLUME + 63) / 64;
	private static final int OUTER_WORDS = (OUTER_SIZE * OUTER_SIZE * OUTER_SIZE + 63) / 64;
	private static final int TINT_WORDS = (BOX_PLANE + 63) / 64;
	/** Largest output of {@link #writeReads}. */
	public static final int MAX_READS_BYTES = (LIGHT_WORDS + OUTER_WORDS) * 8 + 1 + FAST_RESOLVER_SLOTS * (1 + TINT_WORDS * 8 + BOX_PLANE);

	private final long[] lightBits = new long[LIGHT_WORDS];
	private final long[] outerBits = new long[OUTER_WORDS];
	/** Height, from the bottom of the box, each colour in the tint tables was taken at. */
	private final byte[][] fastTintY = new byte[FAST_RESOLVER_SLOTS][BOX_PLANE];
	private final BlockPos.MutableBlockPos tintPos = new BlockPos.MutableBlockPos();
	/** Something was read that {@link #writeReads} cannot describe. */
	private boolean foreignReads = false;
	private boolean hasBlockEntities = false;
	private long blockHash1;
	private long blockHash2;
	private long lightHash;
	private long outerHash;
	private long tintHash;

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

		Arrays.fill(this.outerBits, 0L);
		this.foreignReads = false;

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
		noteOuterRead(pos);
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
		noteOuterRead(pos);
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
		foreignReads = true;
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
			foreignReads = true;
			return sourceRegion != null ? sourceRegion.getBlockTint(pos, resolver) : -1;
		}
		int colIdx = lx * BOX_SIZE + lz;
		int[] table = findOrCreateTintTable(resolver);
		int cached = table[colIdx];
		if (cached != TINT_UNSET) {
			return cached;
		}
		int computed = -1;
		if ((Object) sourceRegion instanceof SliceReads reads) {
			computed = reads.butter$levelTint(pos, resolver);
		} else if (sourceRegion != null) {
			computed = sourceRegion.getBlockTint(pos, resolver);
		}
		if (computed != TINT_UNSET) {
			table[colIdx] = computed;
			noteTintRead(table, colIdx, pos.getY() - minBoxY);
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
		foreignReads = true;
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
		foreignReads = true;
		return sourceRegion != null ? sourceRegion.getLightEngine() : null;
	}

	@Override
	public BlockEntity getBlockEntity(BlockPos pos) {
		foreignReads = true; // whatever its data does to the mesh is not tracked
		return blockEntityAt(pos);
	}

	/** For listing the section's block entities, not for deciding how a block looks. */
	public BlockEntity blockEntityAt(BlockPos pos) {
		return (sourceRegion != null && pos != null) ? sourceRegion.getBlockEntity(pos) : null;
	}

	// ---- what a mesh was built from (see SectionMeshCache) --------------------------------------

	/** Hashes every block of the section and its border. */
	public void hashBlocks() {
		long h1 = 0x243F6A8885A308D3L;
		long h2 = 0x13198A2E03707344L;
		BlockState last = null;
		long id = 0L;
		boolean entities = false;
		for (int i = 0; i < BOX_VOLUME; i++) {
			BlockState state = blockStates[i];
			if (state != last) {
				last = state;
				id = Block.getId(state) + 1L;
				entities |= state.hasBlockEntity();
			}
			h1 = (h1 ^ id) * 0x9E3779B97F4A7C15L;
			h1 ^= h1 >>> 32;
			h2 = Long.rotateLeft(h2 + id * 0xD6E8FEB86659FD93L, 27) * 0xA0761D6478BD642FL;
		}
		blockHash1 = h1;
		blockHash2 = h2;
		hasBlockEntities = entities;
	}

	public long blockHash1() {
		return blockHash1;
	}

	public long blockHash2() {
		return blockHash2;
	}

	/** Whether the section or its border has a block with a block entity. */
	public boolean hasBlockEntities() {
		return hasBlockEntities;
	}

	/** The section's block entities, in the order a build finds them. */
	public void collectBlockEntities(List<BlockEntity> out) {
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (int ly = 0; ly < 16; ly++) {
			for (int lz = 0; lz < 16; lz++) {
				int idx = localIndex(0, ly, lz);
				for (int lx = 0; lx < 16; lx++, idx++) {
					if (blockStates[idx].hasBlockEntity()) {
						BlockEntity entity = blockEntityAt(pos.set(sectionOriginX + lx, sectionOriginY + ly, sectionOriginZ + lz));
						if (entity != null) {
							out.add(entity);
						}
					}
				}
			}
		}
	}

	/** Forgets which light, colours and outer blocks were read so far. */
	public void beginReads() {
		Arrays.fill(skyLight, LIGHT_BYTE_UNSET);
		Arrays.fill(blockLight, LIGHT_BYTE_UNSET);
		Arrays.fill(packedLight, LIGHT_UNSET);
		Arrays.fill(outerBits, 0L);
		Arrays.fill(fastResolvers, null);
		fastResolverCount = 0; // a table is cleared when it is taken again
		overflowTintTables.clear();
		foreignReads = false;
	}

	/** True when the mesh may depend on something {@link #writeReads} cannot describe. */
	public boolean hasForeignReads() {
		return foreignReads;
	}

	public void markForeignRead() {
		foreignReads = true;
	}

	private void noteOuterRead(BlockPos pos) {
		int x = pos.getX() - minBoxX + 1;
		int y = pos.getY() - minBoxY + 1;
		int z = pos.getZ() - minBoxZ + 1;
		if ((x | y | z) < 0 || x >= OUTER_SIZE || y >= OUTER_SIZE || z >= OUTER_SIZE) {
			foreignReads = true;
			return;
		}
		int bit = (y * OUTER_SIZE + z) * OUTER_SIZE + x;
		outerBits[bit >> 6] |= 1L << bit;
	}

	private void noteTintRead(int[] table, int column, int y) {
		for (int i = 0; i < fastResolverCount; i++) {
			if (fastTintTables[i] == table) {
				if (y < 0 || y >= BOX_SIZE || SliceReads.resolverId(fastResolvers[i]) < 0) {
					foreignReads = true;
				}
				fastTintY[i][column] = (byte) y;
				return;
			}
		}
	}

	/** Writes which light, outer blocks and colours were read, and hashes their values. */
	public void writeReads(ByteBuffer out) {
		Arrays.fill(lightBits, 0L);
		for (int i = 0; i < BOX_VOLUME; i++) {
			if (skyLight[i] != LIGHT_BYTE_UNSET || blockLight[i] != LIGHT_BYTE_UNSET) {
				lightBits[i >> 6] |= 1L << i;
			}
		}
		for (long word : lightBits) {
			out.putLong(word);
		}
		for (long word : outerBits) {
			out.putLong(word);
		}
		lightHash = hashLight(lightBits);
		outerHash = hashOuter(outerBits);
		long tints = 1L;
		out.put((byte) fastResolverCount);
		for (int i = 0; i < fastResolverCount; i++) {
			int id = SliceReads.resolverId(fastResolvers[i]);
			out.put((byte) id);
			tints = mix(tints, id);
			int[] table = fastTintTables[i];
			for (int w = 0; w < TINT_WORDS; w++) {
				long word = 0L;
				for (int c = w << 6, end = Math.min(BOX_PLANE, c + 64); c < end; c++) {
					if (table[c] != TINT_UNSET) {
						word |= 1L << c;
					}
				}
				out.putLong(word);
			}
			for (int c = 0; c < BOX_PLANE; c++) {
				if (table[c] != TINT_UNSET) {
					out.put(fastTintY[i][c]);
					tints = mix(tints, table[c]);
				}
			}
		}
		tintHash = tints;
	}

	public long lightHash() {
		return lightHash;
	}

	public long outerHash() {
		return outerHash;
	}

	public long tintHash() {
		return tintHash;
	}

	/** Reads what {@link #writeReads} wrote and compares the same places in the live world. */
	public boolean matchesReads(ByteBuffer in, long light, long outer, long tint) {
		for (int i = 0; i < LIGHT_WORDS; i++) {
			lightBits[i] = in.getLong();
		}
		for (int i = 0; i < OUTER_WORDS; i++) {
			outerBits[i] = in.getLong();
		}
		if (hashOuter(outerBits) != outer || hashLight(lightBits) != light) {
			return false;
		}
		long tints = 1L;
		long[] columns = new long[TINT_WORDS];
		for (int n = in.get(); n > 0; n--) {
			int id = in.get();
			ColorResolver resolver = SliceReads.resolver(id);
			if (resolver == null) {
				return false;
			}
			tints = mix(tints, id);
			for (int w = 0; w < TINT_WORDS; w++) {
				columns[w] = in.getLong();
			}
			for (int w = 0; w < TINT_WORDS; w++) {
				for (long left = columns[w]; left != 0L; left &= left - 1L) {
					int c = (w << 6) + Long.numberOfTrailingZeros(left);
					tintPos.set(minBoxX + c / BOX_SIZE, minBoxY + in.get(), minBoxZ + c % BOX_SIZE);
					tints = mix(tints, getBlockTint(tintPos, resolver));
				}
			}
		}
		return tints == tint;
	}

	private long hashLight(long[] bits) {
		long h = 1L;
		for (int w = 0; w < bits.length; w++) {
			for (long left = bits[w]; left != 0L; left &= left - 1L) {
				int idx = (w << 6) + Long.numberOfTrailingZeros(left);
				h = mix(h, ((long) idx << 16) | ((long) getSkyLightAtIndex(idx) << 8) | getBlockLightAtIndex(idx));
			}
		}
		return h;
	}

	private long hashOuter(long[] bits) {
		long h = 1L;
		for (int w = 0; w < bits.length; w++) {
			for (long left = bits[w]; left != 0L; left &= left - 1L) {
				int bit = (w << 6) + Long.numberOfTrailingZeros(left);
				int x = bit % OUTER_SIZE;
				int z = (bit / OUTER_SIZE) % OUTER_SIZE;
				int y = bit / (OUTER_SIZE * OUTER_SIZE);
				probePos.set(minBoxX - 1 + x, minBoxY - 1 + y, minBoxZ - 1 + z);
				h = mix(h, ((long) bit << 32) | Block.getId(sourceRegion.getBlockState(probePos)));
			}
		}
		return h;
	}

	private static long mix(long hash, long value) {
		long h = (hash ^ value) * 0x9E3779B97F4A7C15L;
		h ^= h >>> 32;
		h *= 0xD6E8FEB86659FD93L;
		return h ^ (h >>> 29);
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
