package com.butter.opt.chunk.mesh;

import com.butter.opt.chunk.cache.SliceReads;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ColorResolver;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * The biome colours read while one section is built.
 *
 * <p>A column with one biome within reach has one colour at every height, so it is worked out once. Where biomes meet,
 * side by side or on top of each other (a lush cave under a plain), the colour depends on the height as well and every
 * block gets its own, as in the game.
 */
final class SliceTints {
	private static final int SIZE = ButterSectionSlice.BOX_SIZE;
	private static final int PLANE = ButterSectionSlice.BOX_PLANE;
	private static final int VOLUME = ButterSectionSlice.BOX_VOLUME;
	private static final int UNSET = Integer.MIN_VALUE;
	private static final int SLOTS = 4;
	private static final int COLUMN_WORDS = (PLANE + 63) / 64;
	private static final int BLOCK_WORDS = (VOLUME + 63) / 64;
	/** Largest output of {@link #write}. */
	static final int MAX_BYTES = 1 + SLOTS * (1 + COLUMN_WORDS * 8 + PLANE + 1 + BLOCK_WORDS * 8);

	private final Table[] tables = new Table[SLOTS];
	private int used = 0;
	private final long[] mixed = new long[COLUMN_WORDS];
	private boolean mixedKnown = false;
	private final BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();

	private RenderSectionRegion region;
	private int minX;
	private int minY;
	private int minZ;
	/** A colour was read that {@link #write} cannot describe. */
	private boolean foreign = false;
	private long hash;

	/** Colours of one resolver: by column, and by block (made on first use) for the columns that need it. */
	private static final class Table {
		private ColorResolver resolver;
		private final int[] columns = new int[PLANE];
		/** Height, from the bottom of the box, each column's colour was taken at. */
		private final byte[] heights = new byte[PLANE];
		private int[] blocks;
		private boolean blocksUsed;

		private void take(ColorResolver resolver) {
			this.resolver = resolver;
			this.blocksUsed = false;
			Arrays.fill(columns, UNSET);
		}

		private int[] blocks() {
			if (!blocksUsed) {
				if (blocks == null) {
					blocks = new int[VOLUME];
				}
				Arrays.fill(blocks, UNSET);
				blocksUsed = true;
			}
			return blocks;
		}
	}

	/** Starts over for the box with this lowest corner. */
	void begin(RenderSectionRegion region, int minX, int minY, int minZ) {
		this.region = region;
		this.minX = minX;
		this.minY = minY;
		this.minZ = minZ;
		this.mixedKnown = false;
		forget();
	}

	/** Forgets the colours read so far. */
	void forget() {
		used = 0; // a table is cleared when it is taken again
		foreign = false;
	}

	boolean isForeign() {
		return foreign;
	}

	int get(BlockPos pos, ColorResolver resolver) {
		int lx = pos.getX() - minX;
		int ly = pos.getY() - minY;
		int lz = pos.getZ() - minZ;
		Table table;
		if ((lx | ly | lz) < 0 || lx >= SIZE || ly >= SIZE || lz >= SIZE || (table = table(resolver)) == null) {
			foreign = true;
			return region != null ? region.getBlockTint(pos, resolver) : -1;
		}
		int column = lx * SIZE + lz;
		if (isMixed(column)) {
			int[] blocks = table.blocks();
			int block = ly * PLANE + column;
			int color = blocks[block];
			if (color == UNSET) {
				blocks[block] = color = compute(pos, resolver);
			}
			return color;
		}
		int color = table.columns[column];
		if (color == UNSET) {
			table.columns[column] = color = compute(pos, resolver);
			table.heights[column] = (byte) ly;
		}
		return color;
	}

	private Table table(ColorResolver resolver) {
		for (int i = 0; i < used; i++) {
			if (tables[i].resolver == resolver) {
				return tables[i];
			}
		}
		if (used == SLOTS) {
			return null;
		}
		if (tables[used] == null) {
			tables[used] = new Table();
		}
		if (SliceReads.resolverId(resolver) < 0) {
			foreign = true;
		}
		tables[used].take(resolver);
		return tables[used++];
	}

	private int compute(BlockPos pos, ColorResolver resolver) {
		if ((Object) region instanceof SliceReads reads) {
			return reads.butter$levelTint(pos, resolver);
		}
		return region != null ? region.getBlockTint(pos, resolver) : -1;
	}

	private boolean isMixed(int column) {
		if (!mixedKnown) {
			mixedKnown = true;
			if ((Object) region instanceof SliceReads reads) {
				reads.butter$markMixedColumns(minX, minY, minZ, SIZE, mixed);
			} else {
				Arrays.fill(mixed, -1L);
			}
		}
		return (mixed[column >> 6] >>> column & 1L) != 0L;
	}

	// ---- what a mesh was built from (see SectionMeshCache) --------------------------------------

	/** Writes which colours were read, and hashes them. */
	void write(ByteBuffer out) {
		long h = 1L;
		out.put((byte) used);
		for (int i = 0; i < used; i++) {
			Table table = tables[i];
			int id = SliceReads.resolverId(table.resolver);
			out.put((byte) id);
			h = ButterSectionSlice.mix(h, id);
			h = writeBits(out, table.columns, COLUMN_WORDS, h);
			for (int c = 0; c < PLANE; c++) {
				if (table.columns[c] != UNSET) {
					out.put(table.heights[c]);
				}
			}
			out.put((byte) (table.blocksUsed ? 1 : 0));
			if (table.blocksUsed) {
				h = writeBits(out, table.blocks, BLOCK_WORDS, h);
			}
		}
		hash = h;
	}

	private static long writeBits(ByteBuffer out, int[] colors, int words, long h) {
		for (int w = 0; w < words; w++) {
			long word = 0L;
			for (int c = w << 6, end = Math.min(colors.length, c + 64); c < end; c++) {
				if (colors[c] != UNSET) {
					word |= 1L << c;
					h = ButterSectionSlice.mix(h, colors[c]);
				}
			}
			out.putLong(word);
		}
		return h;
	}

	long hash() {
		return hash;
	}

	/** Reads what {@link #write} wrote and compares the colours of the same places in the live world. */
	boolean matches(ByteBuffer in, long expected) {
		long h = 1L;
		long[] bits = new long[COLUMN_WORDS];
		for (int n = in.get(); n > 0; n--) {
			int id = in.get();
			ColorResolver resolver = SliceReads.resolver(id);
			if (resolver == null) {
				return false;
			}
			h = ButterSectionSlice.mix(h, id);
			for (int w = 0; w < COLUMN_WORDS; w++) {
				bits[w] = in.getLong();
			}
			for (int w = 0; w < COLUMN_WORDS; w++) {
				for (long left = bits[w]; left != 0L; left &= left - 1L) {
					int c = (w << 6) + Long.numberOfTrailingZeros(left);
					if (isMixed(c)) {
						return false; // built when one colour did for the whole column
					}
					h = ButterSectionSlice.mix(h, colorAt(c, in.get(), resolver));
				}
			}
			if (in.get() != 0) {
				for (int w = 0; w < BLOCK_WORDS; w++) {
					for (long left = in.getLong(); left != 0L; left &= left - 1L) {
						int b = (w << 6) + Long.numberOfTrailingZeros(left);
						h = ButterSectionSlice.mix(h, colorAt(b % PLANE, b / PLANE, resolver));
					}
				}
			}
		}
		return h == expected;
	}

	private int colorAt(int column, int height, ColorResolver resolver) {
		return get(probe.set(minX + column / SIZE, minY + height, minZ + column % SIZE), resolver);
	}
}
