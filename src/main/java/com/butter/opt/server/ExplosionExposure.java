package com.butter.opt.server;

import com.butter.config.ButterConfigManager;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.Locale;

/**
 * Faster "how much of this entity does the blast see", with vanilla's results.
 *
 * <p>For each entity in reach, vanilla traces a line from a grid of points on the entity (8 for an item,
 * 27 for TNT, 45 for a player) to the explosion's center, and counts the lines no block stops. It asks for
 * block collision only, ignoring fluids, yet at every block on every line it still reads the fluid, asks
 * the fluid's shape, and on a hit computes the block's interaction shape too, all of which only matter
 * for the exact hit point, which nobody reads: only "stopped or not" is used. Butter traces the same
 * lines through the same blocks and asks the same collision shape, and remembers each block's shape for
 * the rest of that entity's lines, since nothing in the world changes in between.
 *
 * <p>Skipped when Slabbed is installed, since it replaces this same trace with its own.
 */
public final class ExplosionExposure {
	public static final boolean SLABBED = FabricLoader.getInstance().isModLoaded("slabbed");

	private static final int BITS = 10;
	private static final int SIZE = 1 << BITS;
	private static final int MASK = SIZE - 1;

	private static final ThreadLocal<Cache> CACHE = ThreadLocal.withInitial(Cache::new);

	private static long lines;
	private static long blocksRead;
	private static long blocksRemembered;

	private ExplosionExposure() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return !SLABBED && config.general.modEnabled && config.server.fastExplosions && !ServerTweaks.LITHIUM;
	}

	/** Starts a new entity: shapes remembered for the previous one are forgotten. */
	public static void beginEntity() {
		Cache cache = CACHE.get();
		cache.stamp++;
		if (cache.stamp == 0) {
			java.util.Arrays.fill(cache.stamps, 0);
			cache.stamp = 1;
		}
	}

	public static Cache cache() {
		lines++;
		return CACHE.get();
	}

	public static long[] beginBench() {
		return new long[]{lines, blocksRead, blocksRemembered};
	}

	public static String statsText(long[] start) {
		if (ServerTweaks.LITHIUM) {
			return "Dano de explosão -> feito pelo Lithium" + System.lineSeparator();
		}
		if (SLABBED) {
			return "Dano de explosão -> pulado (Slabbed)" + System.lineSeparator();
		}
		if (!isEnabled()) {
			return "Dano de explosão -> desligado" + System.lineSeparator();
		}
		return String.format(Locale.ROOT, "Dano de explosão -> %d linhas, %d blocos lidos, %d lembrados%n",
			lines - start[0], blocksRead - start[1], blocksRemembered - start[2]);
	}

	/** Direct-mapped memory of collision shapes for one entity's lines. */
	public static final class Cache {
		int stamp = 1;
		final int[] stamps = new int[SIZE];
		final long[] keys = new long[SIZE];
		final VoxelShape[] shapes = new VoxelShape[SIZE];

		public VoxelShape get(long key) {
			int slot = (int) it.unimi.dsi.fastutil.HashCommon.mix(key) & MASK;
			if (this.stamps[slot] == this.stamp && this.keys[slot] == key) {
				blocksRemembered++;
				return this.shapes[slot];
			}
			return null;
		}

		public void put(long key, VoxelShape shape) {
			blocksRead++;
			int slot = (int) it.unimi.dsi.fastutil.HashCommon.mix(key) & MASK;
			this.stamps[slot] = this.stamp;
			this.keys[slot] = key;
			this.shapes[slot] = shape;
		}
	}
}
