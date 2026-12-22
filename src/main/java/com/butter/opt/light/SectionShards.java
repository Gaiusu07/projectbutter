package com.butter.opt.light;

/**
 * How the sharded light maps split the world: one shard per 4x4 chunk columns, on a 16x16 grid that
 * repeats every 64 chunks. A light update touches a few neighbouring columns, so it lands in a few shards.
 */
final class SectionShards {
	static final int COUNT = 256;

	private SectionShards() {
	}

	/** Shard of a packed section position ({@code SectionPos.asLong}: x in the top 22 bits, then z, then y). */
	static int of(long section) {
		int x = (int) (section >> 44);
		int z = (int) (section << 22 >> 44);
		return (x & 15) | (z & 15) << 4;
	}
}
