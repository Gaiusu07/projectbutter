package com.butter.metrics;

import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.mojang.blaze3d.systems.RenderSystem;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Where the heap allocations come from during a benchmark, which is what decides how often the
 * garbage collector runs and so many of the frametime spikes in large modpacks.
 *
 * <ul>
 *   <li>Bytes per frame phase on the render thread: each timed phase also reads the thread's
 *   allocation counter (a HotSpot per-thread counter, a few nanoseconds to read).</li>
 *   <li>Bytes per thread group (render, chunk workers, network, integrated server...).</li>
 *   <li>Per mod and per code location, from JFR allocation samples ({@link AllocationSampler}),
 *   parsed after the run and written next to the report.</li>
 * </ul>
 */
public final class AllocationProfiler {
	private static final int RING = 64;
	private static final AllocationProfiler INSTANCE = new AllocationProfiler();

	public static AllocationProfiler getInstance() {
		return INSTANCE;
	}

	private final com.sun.management.ThreadMXBean threads;

	// Render-thread phase accounting while a benchmark runs (render thread only).
	private volatile boolean phaseTracking;
	private final long[] ringNanos = new long[RING];
	private final long[] ringBytes = new long[RING];
	private int ringPos;
	private final long[] phaseBytes = new long[FramePhase.COUNT];

	private AllocationProfiler() {
		com.sun.management.ThreadMXBean bean = null;
		try {
			if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean sun
				&& sun.isThreadAllocatedMemorySupported()) {
				if (!sun.isThreadAllocatedMemoryEnabled()) {
					sun.setThreadAllocatedMemoryEnabled(true);
				}
				bean = sun;
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.debug("[Butter] Per-thread allocation counters unavailable.", t);
		}
		threads = bean;
	}

	public boolean isAvailable() {
		return threads != null;
	}

	private long currentThreadBytes() {
		try {
			return threads.getCurrentThreadAllocatedBytes();
		} catch (Throwable t) {
			return -1L;
		}
	}

	// ---- Phases (called from ButterMetrics.phaseStart / phaseEnd) -------------------------------

	void onPhaseStart(long startNanos) {
		if (!phaseTracking || startNanos == 0L || !RenderSystem.isOnRenderThread()) {
			return;
		}
		int i = ringPos++ & (RING - 1);
		ringNanos[i] = startNanos;
		ringBytes[i] = currentThreadBytes();
	}

	void onPhaseEnd(FramePhase phase, long startNanos) {
		if (!phaseTracking || startNanos == 0L || !RenderSystem.isOnRenderThread()) {
			return;
		}
		for (int k = 1; k <= RING; k++) {
			int i = (ringPos - k) & (RING - 1);
			if (ringNanos[i] == startNanos) {
				long start = ringBytes[i];
				ringNanos[i] = 0L;
				if (start >= 0L) {
					long now = currentThreadBytes();
					if (now >= start) {
						phaseBytes[phase.ordinal()] += now - start;
					}
				}
				return;
			}
		}
	}

	// ---- Sessions ------------------------------------------------------------------------------

	/** Starts measuring; {@code withSampler} also records JFR samples (skipped for quiet runs). */
	public Session begin(boolean withSampler) {
		Session session = new Session();
		if (threads != null) {
			session.startThreads = snapshotThreads();
			session.startRenderBytes = RenderSystem.isOnRenderThread() ? currentThreadBytes() : -1L;
			java.util.Arrays.fill(phaseBytes, 0L);
			java.util.Arrays.fill(ringNanos, 0L);
			phaseTracking = true;
		}
		session.startNanos = System.nanoTime();
		if (withSampler && ButterConfigManager.get().general.benchAllocationProfiling) {
			session.sampler = AllocationSampler.tryStart();
		}
		return session;
	}

	private Map<Long, ThreadSample> snapshotThreads() {
		Map<Long, ThreadSample> out = new HashMap<>();
		try {
			long[] ids = threads.getAllThreadIds();
			long[] bytes = threads.getThreadAllocatedBytes(ids);
			ThreadInfo[] infos = threads.getThreadInfo(ids, 0);
			for (int i = 0; i < ids.length; i++) {
				if (bytes[i] >= 0L && infos[i] != null) {
					out.put(ids[i], new ThreadSample(infos[i].getThreadName(), bytes[i]));
				}
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.debug("[Butter] Could not read thread allocation counters.", t);
		}
		return out;
	}

	/** Ends the cheap counters and returns the report section; the JFR part finishes in the background. */
	public String finish(Session session, int frames, String reportBaseName) {
		phaseTracking = false;
		double seconds = Math.max(1e-3, (System.nanoTime() - session.startNanos) / 1e9);
		StringBuilder sb = new StringBuilder();
		if (threads == null) {
			sb.append("Allocations -> no per-thread counters on this JVM\n");
		} else {
			long renderBytes = session.startRenderBytes >= 0L && RenderSystem.isOnRenderThread()
				? currentThreadBytes() - session.startRenderBytes
				: -1L;
			Map<Long, ThreadSample> end = snapshotThreads();
			Map<String, long[]> groups = new HashMap<>();
			long total = 0L;
			for (Map.Entry<Long, ThreadSample> e : end.entrySet()) {
				ThreadSample before = session.startThreads.get(e.getKey());
				long delta = e.getValue().bytes - (before != null ? before.bytes : 0L);
				if (delta <= 0L) {
					continue;
				}
				total += delta;
				long[] g = groups.computeIfAbsent(groupName(e.getValue().name), k -> new long[2]);
				g[0] += delta;
				g[1]++;
			}
			sb.append(String.format(Locale.ROOT,
				"Allocations (whole JVM) -> %.0f MB/s (%.1f MB in this run)%s%n",
				total / seconds / 1048576.0, total / 1048576.0,
				renderBytes >= 0L && frames > 0
					? String.format(Locale.ROOT, " | render thread: %.0f KB per frame (%.0f MB/s)", renderBytes / 1024.0 / frames, renderBytes / seconds / 1048576.0)
					: ""));
			List<Map.Entry<String, long[]>> sorted = new ArrayList<>(groups.entrySet());
			sorted.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
			sb.append("Allocations per thread -> ");
			for (int i = 0; i < Math.min(8, sorted.size()); i++) {
				Map.Entry<String, long[]> e = sorted.get(i);
				if (i > 0) {
					sb.append(" | ");
				}
				sb.append(String.format(Locale.ROOT, "%s%s: %.1f MB/s (%.0f%%)",
					e.getKey(), e.getValue()[1] > 1 ? " ×" + e.getValue()[1] : "",
					e.getValue()[0] / seconds / 1048576.0, total > 0 ? 100.0 * e.getValue()[0] / total : 0.0));
			}
			sb.append('\n');
			if (frames > 0) {
				List<Integer> order = new ArrayList<>();
				for (int k = 0; k < FramePhase.COUNT; k++) {
					if (phaseBytes[k] > 0L) {
						order.add(k);
					}
				}
				order.sort((a, b) -> Long.compare(phaseBytes[b], phaseBytes[a]));
				if (!order.isEmpty()) {
					sb.append("Allocations per phase (render thread, KB per frame) -> ");
					for (int i = 0; i < Math.min(10, order.size()); i++) {
						int k = order.get(i);
						if (i > 0) {
							sb.append(" | ");
						}
						sb.append(String.format(Locale.ROOT, "%s: %.0f", FramePhase.VALUES[k].label().trim(), phaseBytes[k] / 1024.0 / frames));
					}
					sb.append('\n');
				}
			}
		}
		if (session.sampler != null) {
			session.sampler.finishAsync(reportBaseName, seconds);
			sb.append("Allocations per mod and code location -> JFR sampling being read; the result goes to the log and to config/butter-benchmarks/")
				.append(reportBaseName).append("-allocations.txt\n");
		} else if (ButterConfigManager.get().general.benchAllocationProfiling && AllocationSampler.unavailableReason() != null) {
			sb.append("Allocations per mod -> JFR sampling unavailable: ").append(AllocationSampler.unavailableReason()).append('\n');
		}
		return sb.toString();
	}

	/** "Worker-Main-12" and "Worker-Main-3" are one group; so are "Netty Client IO #4" and "#7". */
	static String groupName(String name) {
		if (name == null || name.isEmpty()) {
			return "?";
		}
		String g = name.replaceAll("\\d+", "#").replaceAll("[\\s#\\-_]+$", "");
		return g.isEmpty() ? name : g;
	}

	public static final class Session {
		Map<Long, ThreadSample> startThreads = Map.of();
		long startRenderBytes = -1L;
		long startNanos;
		AllocationSampler sampler;
	}

	private record ThreadSample(String name, long bytes) {
	}
}
