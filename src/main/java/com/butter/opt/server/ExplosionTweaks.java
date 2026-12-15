package com.butter.opt.server;

import com.butter.config.ButterConfigManager;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Locale;

/**
 * Faster explosion block rays, with vanilla's results.
 *
 * <p>An explosion casts 1352 rays from its center, each in steps of 0.3 blocks. At every step vanilla makes
 * a new position, reads the block and the fluid there, and asks the blast resistance again, although the
 * step usually lands on the same block as the step before, and the blocks near the center are crossed by
 * hundreds of rays. Nothing in the world changes while the rays are cast, so Butter remembers each block it
 * read in this explosion: its position, block, whether it is inside the world and its resistance. The rays
 * run the same float math in the same order and use the same random numbers; the check of whether the block
 * breaks at the ray's remaining power still runs at every step, as in vanilla.
 */
public final class ExplosionTweaks {
	private static final int BITS = 12;
	private static final int SIZE = 1 << BITS;
	private static final int MASK = SIZE - 1;

	private static final ThreadLocal<Cache> CACHE = ThreadLocal.withInitial(Cache::new);

	private static long explosions;
	private static long steps;
	private static long reads;

	private ExplosionTweaks() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.server.fastExplosions && !ServerTweaks.LITHIUM;
	}

	/** The cache for one explosion: the thread's own one, or a fresh one if that is already in use. */
	public static Cache open() {
		Cache cache = CACHE.get();
		if (cache.inUse) {
			cache = new Cache();
		}
		cache.inUse = true;
		cache.stamp++;
		if (cache.stamp == 0) {
			java.util.Arrays.fill(cache.stamps, 0);
			cache.stamp = 1;
		}
		explosions++;
		return cache;
	}

	public static void close(Cache cache, long rayStepCount, long readCount) {
		cache.inUse = false;
		steps += rayStepCount;
		reads += readCount;
	}

	public static long[] beginBench() {
		return new long[]{explosions, steps, reads};
	}

	public static String statsText(long[] start) {
		if (ServerTweaks.LITHIUM) {
			return "Explosões -> feito pelo Lithium" + System.lineSeparator();
		}
		if (!isEnabled()) {
			return "Explosões -> desligado" + System.lineSeparator();
		}
		long s = steps - start[1];
		long r = reads - start[2];
		return String.format(Locale.ROOT, "Explosões -> %d explosões, %d passos de raio, %d leituras de bloco (%d evitadas)%n",
			explosions - start[0], s, r, s - r);
	}

	/** Direct-mapped memory of the blocks read by one explosion's rays. */
	public static final class Cache {
		boolean inUse;
		int stamp;
		final int[] stamps = new int[SIZE];
		final long[] keys = new long[SIZE];
		public final BlockPos[] positions = new BlockPos[SIZE];
		public final BlockState[] states = new BlockState[SIZE];
		public final float[] resistances = new float[SIZE];
		/** Bit 0: inside the world. Bit 1: has a resistance. */
		public final byte[] flags = new byte[SIZE];

		/** The slot holding {@code key}, or {@code -1 - slot} for the slot to fill. */
		public int find(long key) {
			int slot = (int) it.unimi.dsi.fastutil.HashCommon.mix(key) & MASK;
			if (this.stamps[slot] == this.stamp && this.keys[slot] == key) {
				return slot;
			}
			return -1 - slot;
		}

		public void fill(int slot, long key) {
			this.stamps[slot] = this.stamp;
			this.keys[slot] = key;
		}
	}
}
