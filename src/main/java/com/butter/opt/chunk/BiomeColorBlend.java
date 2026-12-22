package com.butter.opt.chunk;

import com.butter.opt.modpack.SectionBiomeLightCache;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The averaged biome colour of water, grass and leaves, with the same result as vanilla's
 * {@code ClientLevel.calculateBlockTint} for less work.
 *
 * <p>Vanilla looks up the biome of all 25 columns around each block (radius 2) and starts over for
 * the next block, although 20 of those columns are the same. Each lookup also weighs eight nearby
 * biome cells against each other. Here every build thread remembers the colour of the columns it
 * has just looked up, and the eight cells are weighed only when they are not all the same biome,
 * in which case the answer is that biome whatever the weights are.
 *
 * <p>Everything remembered is dropped when a chunk loads or biomes change ({@link #invalidate}),
 * at the same points where vanilla drops its own colours.
 */
public final class BiomeColorBlend {
	/** Set when another mod blends biome colours itself. */
	private static final boolean YIELD = isOtherBlenderLoaded();
	private static final AtomicInteger VERSION = new AtomicInteger();
	private static final ThreadLocal<Memo> MEMO = ThreadLocal.withInitial(Memo::new);

	private BiomeColorBlend() {
	}

	private static boolean isOtherBlenderLoaded() {
		FabricLoader loader = FabricLoader.getInstance();
		return loader.isModLoaded("betterbiomeblend") || loader.isModLoaded("better_biome_blend") || loader.isModLoaded("sodium");
	}

	public static boolean isEnabled() {
		return !YIELD && SectionBiomeLightCache.isEnabled();
	}

	/** A chunk loaded, biomes changed or the world changed. */
	public static void invalidate() {
		VERSION.incrementAndGet();
	}

	public static int blend(ClientLevel level, BlockPos pos, ColorResolver resolver, int radius) {
		Memo memo = MEMO.get();
		memo.begin(level, VERSION.get());
		int x = pos.getX();
		int y = pos.getY();
		int z = pos.getZ();
		Colors colors = memo.colors(resolver);
		int red = 0;
		int green = 0;
		int blue = 0;
		for (int cz = z - radius; cz <= z + radius; cz++) {
			for (int cx = x - radius; cx <= x + radius; cx++) {
				int color = colors.get(memo, level, cx, y, cz);
				red += ARGB.red(color);
				green += ARGB.green(color);
				blue += ARGB.blue(color);
			}
		}
		int count = (2 * radius + 1) * (2 * radius + 1);
		return ARGB.color(red / count, green / count, blue / count);
	}

	/**
	 * Marks the columns of a box whose blended colour may change with height: those with more than one biome within reach.
	 * That includes biomes meeting side by side, because the border between them wanders with the height.
	 *
	 * @param mixed bit {@code x * size + z} for each column
	 */
	public static void markMixedColumns(ClientLevel level, int minX, int minY, int minZ, int size, long[] mixed) {
		Arrays.fill(mixed, 0L);
		int radius = Minecraft.getInstance().options.biomeBlendRadius().get();
		int above = YIELD ? radius : 0; // the game blends sideways only
		// Biome cells BiomeManager.getBiome can pick for these blocks.
		int x0 = (minX - radius - 2) >> 2;
		int x1 = ((minX + size - 1 + radius - 2) >> 2) + 1;
		int y0 = (minY - above - 2) >> 2;
		int y1 = ((minY + size - 1 + above - 2) >> 2) + 1;
		int z0 = (minZ - radius - 2) >> 2;
		int z1 = ((minZ + size - 1 + radius - 2) >> 2) + 1;
		if (isOneBiome(level, x0 >> 2, y0 >> 2, z0 >> 2, x1 >> 2, y1 >> 2, z1 >> 2)) {
			return;
		}
		int width = z1 - z0 + 1;
		Biome[] cells = new Biome[(x1 - x0 + 1) * width]; // null where the heights differ
		for (int qx = x0; qx <= x1; qx++) {
			for (int qz = z0; qz <= z1; qz++) {
				Biome biome = level.getNoiseBiome(qx, y0, qz).value();
				for (int qy = y0 + 1; qy <= y1 && biome != null; qy++) {
					if (level.getNoiseBiome(qx, qy, qz).value() != biome) {
						biome = null;
					}
				}
				cells[(qx - x0) * width + qz - z0] = biome;
			}
		}
		for (int x = 0; x < size; x++) {
			int cx0 = ((minX + x - radius - 2) >> 2) - x0;
			int cx1 = ((minX + x + radius - 2) >> 2) + 1 - x0;
			for (int z = 0; z < size; z++) {
				int cz0 = ((minZ + z - radius - 2) >> 2) - z0;
				int cz1 = ((minZ + z + radius - 2) >> 2) + 1 - z0;
				if (!isOneBiome(cells, width, cx0, cz0, cx1, cz1)) {
					int column = x * size + z;
					mixed[column >> 6] |= 1L << column;
				}
			}
		}
	}

	private static boolean isOneBiome(Biome[] cells, int width, int x0, int z0, int x1, int z1) {
		Biome biome = cells[x0 * width + z0];
		if (biome == null) {
			return false;
		}
		for (int x = x0; x <= x1; x++) {
			for (int z = z0; z <= z1; z++) {
				if (cells[x * width + z] != biome) {
					return false;
				}
			}
		}
		return true;
	}

	/** Whether whole chunk sections hold a single biome, the same in all of them: the usual case, seen without reading any cell. */
	private static boolean isOneBiome(ClientLevel level, int x0, int y0, int z0, int x1, int y1, int z1) {
		Biome biome = null;
		for (int x = x0; x <= x1; x++) {
			for (int z = z0; z <= z1; z++) {
				ChunkAccess chunk = level.getChunk(x, z, ChunkStatus.BIOMES, false);
				if (chunk == null) {
					return false;
				}
				for (int y = Math.max(y0, chunk.getMinSectionY()), top = Math.min(y1, chunk.getMaxSectionY()); y <= top; y++) {
					LevelChunkSection section = chunk.getSection(chunk.getSectionIndexFromSectionY(y));
					if (!(section.getBiomes() instanceof PalettedContainer<Holder<Biome>> container) || container.bitsPerEntry() != 0) {
						return false;
					}
					Biome here = section.getNoiseBiome(0, 0, 0).value();
					if (biome != null && here != biome) {
						return false;
					}
					biome = here;
				}
			}
		}
		return biome != null;
	}

	/** What one thread remembers. Entries belong to the current {@link #epoch}; older ones do not count. */
	private static final class Memo {
		private static final int CELLS = 1024;
		private static final int RESOLVERS = 4;

		private final long[] cellKeys = new long[CELLS];
		private final int[] cellEpochs = new int[CELLS];
		/** The one biome of all eight cells around, or null when they differ. */
		private final Biome[] cellBiomes = new Biome[CELLS];
		private final Colors[] colors = new Colors[RESOLVERS];
		private int nextColors = 0;
		private WeakReference<ClientLevel> level = new WeakReference<>(null);
		private int version = -1;
		private int epoch = 1;

		void begin(ClientLevel current, int currentVersion) {
			if (version != currentVersion || level.get() != current) {
				if (level.get() != current) {
					level = new WeakReference<>(current);
				}
				version = currentVersion;
				epoch++;
			}
		}

		Colors colors(ColorResolver resolver) {
			for (Colors c : colors) {
				if (c != null && c.resolver == resolver) {
					return c;
				}
			}
			int slot = nextColors;
			nextColors = (nextColors + 1) % RESOLVERS;
			return colors[slot] = new Colors(resolver);
		}

		Biome biome(ClientLevel current, int x, int y, int z) {
			// The same cell BiomeManager.getBiome starts from; it picks one of the eight at +0/+1.
			int qx = (x - 2) >> 2;
			int qy = (y - 2) >> 2;
			int qz = (z - 2) >> 2;
			int slot = (qx & 15) | ((qz & 15) << 4) | ((qy & 3) << 8);
			long key = BlockPos.asLong(qx, qy, qz);
			Biome only;
			if (cellEpochs[slot] == epoch && cellKeys[slot] == key) {
				only = cellBiomes[slot];
			} else {
				only = current.getNoiseBiome(qx, qy, qz).value();
				for (int i = 1; i < 8 && only != null; i++) {
					if (current.getNoiseBiome(qx + (i & 1), qy + ((i >> 1) & 1), qz + (i >> 2)).value() != only) {
						only = null;
					}
				}
				cellKeys[slot] = key;
				cellBiomes[slot] = only;
				cellEpochs[slot] = epoch;
			}
			return only != null ? only : current.getBiomeManager().getBiome(x, y, z).value();
		}
	}

	private static final class Colors {
		/** Wider than a section with its border and the default radius on both sides (22). */
		private static final int SPAN = 32;

		private final ColorResolver resolver;
		private final long[] keys = new long[SPAN * SPAN];
		private final int[] epochs = new int[SPAN * SPAN];
		private final int[] values = new int[SPAN * SPAN];

		private Colors(ColorResolver resolver) {
			this.resolver = resolver;
		}

		int get(Memo memo, ClientLevel level, int x, int y, int z) {
			int slot = (x & (SPAN - 1)) | ((z & (SPAN - 1)) * SPAN);
			long key = BlockPos.asLong(x, y, z);
			if (epochs[slot] == memo.epoch && keys[slot] == key) {
				return values[slot];
			}
			int color = resolver.getColor(memo.biome(level, x, y, z), x, z);
			keys[slot] = key;
			values[slot] = color;
			epochs[slot] = memo.epoch;
			return color;
		}
	}
}
