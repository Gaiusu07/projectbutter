package com.butter.opt.chunk.buffer;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.Arrays;

/**
 * How much vertex memory regions at each height end up using, learned while playing.
 *
 * <p>A region's buffer used to start at 512 KB and grow by half each time it filled, copying everything it held:
 * about eight copies for a full region. Regions at the same height tend to hold similar amounts (sky, surface,
 * caves), so a new region starts at the size the smaller quarter of its height's regions settled at: most regions
 * then grow a few times less, and nearly-empty ones waste little. Past the size only the largest tenth of its height
 * reach, a region grows by a quarter instead of a half, so the fullest regions keep less empty room. Nothing is learned yet at first: then the old
 * start applies.
 */
final class RegionSizeLearner {
	private static final int SAMPLES = 32;
	private static final int MIN_SAMPLES = 6;
	private static final int MAX_START_BYTES = 16 * 1024 * 1024;

	private final Int2ObjectOpenHashMap<int[]> samples = new Int2ObjectOpenHashMap<>();
	private final Int2ObjectOpenHashMap<int[]> counts = new Int2ObjectOpenHashMap<>();

	synchronized void record(int regionY, int usedBytes) {
		if (usedBytes <= 0) {
			return;
		}
		int[] ring = samples.computeIfAbsent(regionY, y -> new int[SAMPLES]);
		int[] count = counts.computeIfAbsent(regionY, y -> new int[1]);
		ring[count[0] % SAMPLES] = usedBytes;
		count[0]++;
	}

	/** Size a new region at this height starts at; {@code fallback} until enough regions settled. */
	synchronized int startBytes(int regionY, int fallback) {
		int p = percentile(regionY, 0.25);
		return p <= 0 ? fallback : Math.max(fallback, Math.min(MAX_START_BYTES, p));
	}

	/** Size past which a region at this height grows slowly (only the largest tenth get there); {@code Integer.MAX_VALUE} while unknown. */
	synchronized int typicalBytes(int regionY) {
		int p = percentile(regionY, 0.9);
		return p <= 0 ? Integer.MAX_VALUE : p;
	}

	private int percentile(int regionY, double q) {
		int[] ring = samples.get(regionY);
		int[] count = counts.get(regionY);
		if (ring == null || count[0] < MIN_SAMPLES) {
			return 0;
		}
		int n = Math.min(count[0], SAMPLES);
		int[] sorted = Arrays.copyOf(ring, n);
		Arrays.sort(sorted);
		return sorted[(int) (n * q)];
	}
}
