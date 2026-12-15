package com.butter.metrics;

import java.util.Locale;

/**
 * How much the integrated server's light thread works ({@code ThreadedLevelLightEngine.runUpdate}): the
 * share of wall time it is busy and the cost per chunk lit. Exploring new terrain waits on this thread,
 * so a high share means the light engine limits how fast chunks appear.
 */
public final class ServerLightStats {
	private static long busyNanos;
	private static long maxBatchNanos;
	private static long batches;
	private static long chunksLit;
	private static long firstNanos;

	private ServerLightStats() {
	}

	public static synchronized void batch(long start, long nanos) {
		if (firstNanos == 0L) {
			firstNanos = start;
		}
		busyNanos += nanos;
		batches++;
		maxBatchNanos = Math.max(maxBatchNanos, nanos);
	}

	public static synchronized void chunkLit() {
		chunksLit++;
	}

	/** World-exit line, or null when the light thread did nothing. */
	public static synchronized String takeSummary() {
		if (batches == 0L) {
			chunksLit = 0L;
			return null;
		}
		double wallMs = Math.max(1.0, (System.nanoTime() - firstNanos) / 1e6);
		String s = String.format(Locale.ROOT,
			"[Butter] Server light thread: busy %.1f%% of the time (%.0f ms of %.0f s), %d chunks lit (%.2f ms each), %d batches, longest %.1f ms",
			100.0 * busyNanos / 1e6 / wallMs, busyNanos / 1e6, wallMs / 1000.0, chunksLit,
			chunksLit > 0 ? busyNanos / 1e6 / chunksLit : 0.0, batches, maxBatchNanos / 1e6);
		busyNanos = 0L;
		maxBatchNanos = 0L;
		batches = 0L;
		chunksLit = 0L;
		firstNanos = 0L;
		return s;
	}
}
