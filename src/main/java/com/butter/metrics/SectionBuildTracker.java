package com.butter.metrics;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;

import java.util.Locale;

/**
 * Counts sections built again shortly after a build, during a benchmark.
 *
 * <p>Vanilla 26.3 already holds a section's first build until its chunk and the eight around it are
 * loaded with light ({@code SectionUpdateTracker.hasAllNeighbors}, the same rule as Sodium's
 * {@code ChunkTracker}), and Butter keeps that rule. What is left to waste is a section built and then
 * built again within moments, because light or a neighbour arrived late or an update rippled in.
 * This measures how often that happens, so a benchmark shows whether any work remains there.
 */
public final class SectionBuildTracker {
	private static final long WINDOW_NANOS = 3_000_000_000L;
	private static final Long2LongOpenHashMap LAST_BUILD = new Long2LongOpenHashMap();
	private static long builds;
	private static long quickRebuilds;

	private SectionBuildTracker() {
	}

	/** Called from every section compile (any thread). */
	public static void onBuild(long sectionNode) {
		if (!ButterMetrics.getInstance().isSubsystemTimingActive()) {
			return;
		}
		long now = System.nanoTime();
		synchronized (LAST_BUILD) {
			builds++;
			long previous = LAST_BUILD.put(sectionNode, now);
			if (previous != 0L && now - previous < WINDOW_NANOS) {
				quickRebuilds++;
			}
		}
	}

	/** Starts a benchmark's count from zero. */
	public static void beginBench() {
		synchronized (LAST_BUILD) {
			LAST_BUILD.clear();
			LAST_BUILD.trim();
			builds = 0L;
			quickRebuilds = 0L;
		}
	}

	public static String statsText() {
		long b;
		long q;
		int distinct;
		synchronized (LAST_BUILD) {
			b = builds;
			q = quickRebuilds;
			distinct = LAST_BUILD.size();
		}
		if (b == 0L) {
			return "Montagem de seções -> nenhuma seção montada durante o bench" + System.lineSeparator();
		}
		return String.format(Locale.ROOT,
			"Montagem de seções -> %d montagens de %d seções | %d (%.1f%%) remontadas em menos de 3 s (luz/vizinho tardio ou edição)%n",
			b, distinct, q, 100.0 * q / b);
	}
}
