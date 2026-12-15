package com.butter.metrics;

import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;

import java.util.Arrays;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.Consumer;

/**
 * Collects lightweight per-frame timings and subsystem breakdowns for real-time HUD and benchmarks.
 */
public final class ButterMetrics {
	private static final int HISTORY_SIZE = 300;
	private static final long STATS_REFRESH_INTERVAL_NANOS = 250_000_000L;
	private static final ButterMetrics INSTANCE = new ButterMetrics();

	private final long[] frameHistoryNanos = new long[HISTORY_SIZE];
	private final long[] scratchSortedNanos = new long[HISTORY_SIZE];
	private final Object statsLock = new Object();
	private int historyIndex = 0;
	private int historyCount = 0;
	private long historySumNanos = 0L;
	private volatile long lastFrameNanos = 0L;
	private long lastStatsComputeNanos = 0L;
	private volatile int cachedRollingAvgFps = 0;
	private volatile int cachedOnePercentLowFps = 0;

	private final AtomicLong currentFrameChunkNanos = new AtomicLong(0L);
	private final AtomicLong currentFrameVisibilityNanos = new AtomicLong(0L);
	private final AtomicLong currentFrameBlockEntityNanos = new AtomicLong(0L);
	/** Per-phase time of the frame in progress; only written while a benchmark runs. */
	private final AtomicLongArray currentFramePhaseNanos = new AtomicLongArray(FramePhase.COUNT);
	private final AtomicLongArray benchmarkPhaseCalls = new AtomicLongArray(FramePhase.COUNT);
	private List<GarbageCollectorMXBean> gcBeans = null;
	private long lastGcMillis = -1L;

	private final Object benchmarkLock = new Object();
	private ButterBenchmark activeBenchmark = null;
	private volatile boolean benchmarkActive = false;

	private ButterMetrics() {
	}

	public static ButterMetrics getInstance() {
		return INSTANCE;
	}

	/** Frames this long or longer are logged with their phase breakdown while the stall watch runs. */
	private static final long STALL_LOG_NANOS = 250_000_000L;
	private static final long STALL_WATCH_NANOS = 90_000_000_000L;
	private volatile long stallWatchUntilNanos = 0L;

	/**
	 * Starts watching for long frames (world join, dimension change): for the next 90 s every frame
	 * of 250 ms or more is logged with where its time went, so join freezes can be attributed.
	 */
	public void armStallWatch() {
		stallWatchUntilNanos = System.nanoTime() + STALL_WATCH_NANOS;
		sampleGcNanos();
	}

	private boolean isStallWatchActive() {
		long until = stallWatchUntilNanos;
		return until != 0L && System.nanoTime() < until;
	}

	private void logStall(long frameNanos, long[] phases) {
		logPhases(String.format(java.util.Locale.ROOT, "[Butter] Long frame after world load: %.0f ms ->", frameNanos / 1.0e6), frameNanos, phases);
	}

	/** Frames this much slower than usual (and at least {@link #HITCH_MIN_NANOS}) are logged, at most once a second. */
	private static final double HITCH_RATIO = 2.5;
	private static final long HITCH_MIN_NANOS = 40_000_000L;
	private static final long HITCH_LOG_GAP_NANOS = 1_000_000_000L;
	private static final int HITCH_LOG_LIMIT = 300;
	private long lastHitchLogNanos;
	private int hitchLogs;

	private boolean isHitchWatchActive() {
		var general = ButterConfigManager.get().general;
		return general.diagnostics && !general.lowOverheadMode;
	}

	private void checkHitch(long frameNanos, long usualNanos, long[] phases) {
		if (hitchLogs >= HITCH_LOG_LIMIT || usualNanos <= 0L || frameNanos < HITCH_MIN_NANOS || frameNanos < usualNanos * HITCH_RATIO) {
			return;
		}
		long now = System.nanoTime();
		if (now - lastHitchLogNanos < HITCH_LOG_GAP_NANOS) {
			return;
		}
		lastHitchLogNanos = now;
		hitchLogs++;
		String camera = "";
		try {
			var mc = net.minecraft.client.Minecraft.getInstance();
			if (mc.gameRenderer != null && mc.gameRenderer.mainCamera() != null) {
				var pos = mc.gameRenderer.mainCamera().position();
				camera = String.format(java.util.Locale.ROOT, " at y=%.0f", pos.y);
			}
		} catch (Throwable ignored) {
		}
		logPhases(String.format(java.util.Locale.ROOT, "[Butter] Hitch: %.0f ms (usual %.0f ms)%s ->", frameNanos / 1.0e6, usualNanos / 1.0e6, camera), frameNanos, phases);
		HitchStackSampler.getInstance().logFrame(now - frameNanos, now);
	}

	private void logPhases(String header, long frameNanos, long[] phases) {
		StringBuilder sb = new StringBuilder(256);
		sb.append(header);
		long attributed = 0L;
		for (FramePhase phase : FramePhase.VALUES) {
			long ns = phases[phase.ordinal()];
			if (phase.isTopLevel()) {
				attributed += ns;
			}
			if (ns >= 5_000_000L) {
				sb.append(String.format(java.util.Locale.ROOT, " %s=%.0f", phase.label().trim(), ns / 1.0e6));
			}
		}
		sb.append(String.format(java.util.Locale.ROOT, " | outside phases=%.0f ms", Math.max(0L, frameNanos - attributed) / 1.0e6));
		ButterClientMod.LOGGER.info(sb.toString());
	}

	public boolean isContinuousSamplingSuspended() {
		return !benchmarkActive && !isStallWatchActive() && ButterConfigManager.get().general.lowOverheadMode;
	}

	/**
	 * Records a completed client frame and flushes accumulated subsystem timings for that frame.
	 */
	public void recordFrame(long durationNanos) {
		if (isContinuousSamplingSuspended()) {
			return;
		}
		long clamped = Math.max(1L, durationNanos);
		lastFrameNanos = clamped;
		try {
			var mcInst = net.minecraft.client.Minecraft.getInstance();
			if (mcInst != null && mcInst.isSameThread()) {
				HitchStackSampler.getInstance().ensureRunning(!benchmarkActive && isHitchWatchActive());
				com.butter.metrics.FocusStackSampler.getInstance().setEnabled(!benchmarkActive && isHitchWatchActive());
			}
		} catch (Throwable ignored) {
		}

		synchronized (frameHistoryNanos) {
			if (historyCount == HISTORY_SIZE) {
				historySumNanos -= frameHistoryNanos[historyIndex];
			} else {
				historyCount++;
			}
			frameHistoryNanos[historyIndex] = clamped;
			historySumNanos += clamped;
			historyIndex = (historyIndex + 1) % HISTORY_SIZE;
		}

		long chunkNanos = currentFrameChunkNanos.getAndSet(0L);
		long visibilityNanos = currentFrameVisibilityNanos.getAndSet(0L);
		long blockEntityNanos = currentFrameBlockEntityNanos.getAndSet(0L);

		if (!benchmarkActive && isStallWatchActive()) {
			long[] phases = new long[FramePhase.COUNT];
			for (int i = 0; i < FramePhase.COUNT; i++) {
				phases[i] = currentFramePhaseNanos.getAndSet(i, 0L);
			}
			phases[FramePhase.CHUNK_COMPILE.ordinal()] += chunkNanos;
			phases[FramePhase.VISIBILITY.ordinal()] += visibilityNanos;
			phases[FramePhase.GC.ordinal()] += sampleGcNanos();
			if (clamped >= STALL_LOG_NANOS) {
				logStall(clamped, phases);
			}
		} else if (!benchmarkActive && isHitchWatchActive()) {
			long[] phases = new long[FramePhase.COUNT];
			for (int i = 0; i < FramePhase.COUNT; i++) {
				phases[i] = currentFramePhaseNanos.getAndSet(i, 0L);
			}
			phases[FramePhase.CHUNK_COMPILE.ordinal()] += chunkNanos;
			phases[FramePhase.VISIBILITY.ordinal()] += visibilityNanos;
			phases[FramePhase.GC.ordinal()] += sampleGcNanos();
			long usual;
			synchronized (frameHistoryNanos) {
				usual = historyCount > 30 ? (historySumNanos - clamped) / (historyCount - 1) : 0L;
			}
			checkHitch(clamped, usual, phases);
			HitchStackSampler.getInstance().frameEnded(usual);
		}

		ButterBenchmark completed = null;
		if (benchmarkActive) {
			long[] phases = new long[FramePhase.COUNT];
			for (int i = 0; i < FramePhase.COUNT; i++) {
				phases[i] = currentFramePhaseNanos.getAndSet(i, 0L);
			}
			phases[FramePhase.CHUNK_COMPILE.ordinal()] += chunkNanos;
			phases[FramePhase.VISIBILITY.ordinal()] += visibilityNanos;
			phases[FramePhase.BLOCK_ENTITY_SUBMIT.ordinal()] += blockEntityNanos;
			phases[FramePhase.GC.ordinal()] += sampleGcNanos();
			synchronized (benchmarkLock) {
				if (activeBenchmark != null) {
					boolean finished = activeBenchmark.onFrameSample(clamped, chunkNanos, visibilityNanos, blockEntityNanos, phases);
					if (finished) {
						completed = activeBenchmark;
						activeBenchmark = null;
						benchmarkActive = false;
					}
				}
			}
		}

		if (completed != null) {
			completed.completeAndDispatch();
		}
	}

	public boolean isSubsystemTimingActive() {
		return benchmarkActive || isHitchWatchActive();
	}

	/** Start stamp for {@link #phaseEnd}; 0 (nothing recorded) unless a benchmark runs. */
	public long phaseStart() {
		if (!benchmarkActive && !isStallWatchActive() && !isHitchWatchActive()) {
			return 0L;
		}
		long now = System.nanoTime();
		if (benchmarkActive) {
			AllocationProfiler.getInstance().onPhaseStart(now);
		}
		return now;
	}

	public void phaseEnd(FramePhase phase, long startNanos) {
		if (startNanos != 0L) {
			currentFramePhaseNanos.addAndGet(phase.ordinal(), System.nanoTime() - startNanos);
			benchmarkPhaseCalls.incrementAndGet(phase.ordinal());
			if (benchmarkActive) {
				AllocationProfiler.getInstance().onPhaseEnd(phase, startNanos);
			}
		}
	}

	/** How many times each phase wrapper fired since the current benchmark started. */
	public long[] getBenchmarkPhaseCalls() {
		long[] out = new long[FramePhase.COUNT];
		for (int i = 0; i < FramePhase.COUNT; i++) {
			out[i] = benchmarkPhaseCalls.get(i);
		}
		return out;
	}

	/** GC time accumulated by the JVM since the previous call (millisecond resolution). */
	private long sampleGcNanos() {
		try {
			if (gcBeans == null) {
				gcBeans = ManagementFactory.getGarbageCollectorMXBeans();
			}
			long total = 0L;
			for (GarbageCollectorMXBean bean : gcBeans) {
				// ZGC / Shenandoah "Cycles" and G1 "Concurrent GC" run beside the game: not pauses.
				String name = bean.getName();
				if (name != null && (name.contains("Cycles") || name.contains("Concurrent"))) {
					continue;
				}
				long t = bean.getCollectionTime();
				if (t > 0L) {
					total += t;
				}
			}
			long delta = lastGcMillis < 0L ? 0L : Math.max(0L, total - lastGcMillis);
			lastGcMillis = total;
			return delta * 1_000_000L;
		} catch (Throwable t) {
			return 0L;
		}
	}

	public void recordChunkTime(long durationNanos) {
		if (durationNanos > 0L && !isContinuousSamplingSuspended()) {
			currentFrameChunkNanos.addAndGet(durationNanos);
		}
	}

	public void recordVisibilityTime(long durationNanos) {
		if (durationNanos > 0L && !isContinuousSamplingSuspended()) {
			currentFrameVisibilityNanos.addAndGet(durationNanos);
		}
	}

	public void recordBlockEntityTime(long durationNanos) {
		if (durationNanos > 0L && !isContinuousSamplingSuspended()) {
			currentFrameBlockEntityNanos.addAndGet(durationNanos);
		}
	}

	/**
	 * Starts a 15-second benchmark if one is not already active.
	 */
	public boolean startBenchmark(Consumer<ButterBenchmark.BenchmarkReport> onComplete) {
		return startBenchmark(onComplete, false);
	}

	/**
	 * @param quiet skip the log copy and the report files (used by the auto-tuner, which writes its own report)
	 */
	public boolean startBenchmark(Consumer<ButterBenchmark.BenchmarkReport> onComplete, boolean quiet) {
		synchronized (benchmarkLock) {
			if (activeBenchmark != null && activeBenchmark.isRunning()) {
				return false;
			}
			for (int i = 0; i < FramePhase.COUNT; i++) {
				currentFramePhaseNanos.set(i, 0L);
				benchmarkPhaseCalls.set(i, 0L);
			}
			lastGcMillis = -1L;
			sampleGcNanos();
			activeBenchmark = new ButterBenchmark(report -> {
				if (!quiet) {
					ButterClientMod.LOGGER.info("\n{}", report.toLogReport());
					report.saveReportsToDiskAsync();
				}
				if (onComplete != null) {
					onComplete.accept(report);
				}
			}, quiet);
			benchmarkActive = true;
			return true;
		}
	}

	/**
	 * Checks whether an active benchmark has reached its 15-second window even if frames stalled.
	 */
	public void tickBenchmarkCheck() {
		ButterBenchmark completed = null;
		synchronized (benchmarkLock) {
			if (activeBenchmark != null && activeBenchmark.isExpired()) {
				completed = activeBenchmark;
				activeBenchmark = null;
				benchmarkActive = false;
			}
		}
		if (completed != null) {
			completed.completeAndDispatch();
		}
	}

	public boolean isBenchmarkRunning() {
		synchronized (benchmarkLock) {
			return activeBenchmark != null && activeBenchmark.isRunning();
		}
	}

	public double getBenchmarkRemainingSeconds() {
		synchronized (benchmarkLock) {
			return activeBenchmark != null ? activeBenchmark.getRemainingSeconds() : 0.0;
		}
	}

	/**
	 * Returns smoothed FPS from the rolling frame-time buffer, or 0 if no samples exist yet.
	 */
	public int getCurrentFps() {
		double avgMs = getAverageFrameTimeMs();
		if (avgMs <= 0.0) {
			return 0;
		}
		return (int) Math.round(1000.0 / avgMs);
	}

	public double getLastFrameTimeMs() {
		return lastFrameNanos / 1_000_000.0;
	}

	public double getAverageFrameTimeMs() {
		synchronized (frameHistoryNanos) {
			if (historyCount == 0) {
				return 0.0;
			}
			return (historySumNanos / (double) historyCount) / 1_000_000.0;
		}
	}

	/**
	 * Returns rolling average FPS over up to the last 300 frames (refreshed every 250 ms).
	 */
	public int getRollingAverageFps() {
		refreshRollingStatsIfNeeded();
		return cachedRollingAvgFps;
	}

	/**
	 * Returns rolling 1% low FPS over up to the last 300 frames (refreshed every 250 ms).
	 */
	public int getRollingOnePercentLowFps() {
		refreshRollingStatsIfNeeded();
		return cachedOnePercentLowFps;
	}

	private void refreshRollingStatsIfNeeded() {
		long now = System.nanoTime();
		if (now - lastStatsComputeNanos < STATS_REFRESH_INTERVAL_NANOS && cachedRollingAvgFps > 0) {
			return;
		}
		synchronized (statsLock) {
			now = System.nanoTime();
			if (now - lastStatsComputeNanos < STATS_REFRESH_INTERVAL_NANOS && cachedRollingAvgFps > 0) {
				return;
			}
			int n;
			long sumNanos;
			synchronized (frameHistoryNanos) {
				n = historyCount;
				if (n <= 0) {
					return;
				}
				System.arraycopy(frameHistoryNanos, 0, scratchSortedNanos, 0, n);
				sumNanos = historySumNanos;
			}

			double avgMs = (sumNanos / (double) n) / 1_000_000.0;
			int avgFps = avgMs > 0.0 ? (int) Math.round(1000.0 / avgMs) : 0;

			Arrays.sort(scratchSortedNanos, 0, n);
			int onePercentCount = Math.max(1, (int) Math.ceil(n * 0.01));
			long onePercentSum = 0L;
			for (int i = n - onePercentCount; i < n; i++) {
				onePercentSum += scratchSortedNanos[i];
			}
			double onePercentMeanMs = (onePercentSum / (double) onePercentCount) / 1_000_000.0;
			int onePercentLowFps = onePercentMeanMs > 0.0 ? (int) Math.round(1000.0 / onePercentMeanMs) : 0;

			this.cachedRollingAvgFps = avgFps;
			this.cachedOnePercentLowFps = onePercentLowFps;
			this.lastStatsComputeNanos = now;
		}
	}
}
