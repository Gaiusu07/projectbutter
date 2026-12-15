package com.butter.metrics;

import com.butter.core.ButterClientMod;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Samples the render thread's stack every few milliseconds into a short ring, so a logged hitch
 * can name what the render thread was doing during that frame: the heaviest call path (from the
 * outermost frame inward, following the most-sampled callee while it holds a good share) and the
 * innermost methods seen most often.
 */
public final class HitchStackSampler {
	private static final long INTERVAL_NANOS = 4_000_000L;
	private static final int RING = 512;
	private static final double PATH_SHARE = 0.25;
	private static final int PATH_FRAMES_SHOWN = 16;

	private static final HitchStackSampler INSTANCE = new HitchStackSampler();

	private final long[] times = new long[RING];
	private final StackTraceElement[][] stacks = new StackTraceElement[RING][];
	private int head = 0;
	private volatile Thread target;
	private volatile boolean active;
	// Stacks are only taken once the current frame is already slow: Thread.getStackTrace stops the
	// render thread briefly, and 250 of those a second on normal frames would cost more than they show.
	private volatile long frameStartNanos;
	private volatile long gateNanos = 20_000_000L;
	private Thread worker;

	private HitchStackSampler() {
	}

	public static HitchStackSampler getInstance() {
		return INSTANCE;
	}

	/** Render thread, end of each frame: the next frame starts now; sample it once it passes 1.5x the usual frame. */
	public void frameEnded(long usualNanos) {
		gateNanos = Math.max(20_000_000L, usualNanos * 3L / 2L);
		frameStartNanos = System.nanoTime();
	}

	/** Called on the render thread each frame; starts sampling it the first time. */
	public void ensureRunning(boolean wanted) {
		active = wanted;
		if (!wanted || worker != null) {
			return;
		}
		target = Thread.currentThread();
		worker = new Thread(this::run, "butter-hitch-sampler");
		worker.setDaemon(true);
		worker.setPriority(Thread.MAX_PRIORITY);
		worker.start();
	}

	private void run() {
		long next = System.nanoTime();
		while (true) {
			try {
				next += INTERVAL_NANOS;
				long sleep = next - System.nanoTime();
				if (sleep > 0) {
					Thread.sleep(sleep / 1_000_000L, (int) (sleep % 1_000_000L));
				} else {
					next = System.nanoTime();
				}
				Thread t = target;
				if (!active || t == null) {
					continue;
				}
				if (System.nanoTime() - frameStartNanos < gateNanos) {
					continue;
				}
				StackTraceElement[] st = t.getStackTrace();
				long now = System.nanoTime();
				synchronized (this) {
					times[head] = now;
					stacks[head] = st;
					head = (head + 1) % RING;
				}
			} catch (InterruptedException e) {
				return;
			} catch (Throwable ignored) {
				// Sampling must never disturb the game.
			}
		}
	}

	/** Logs what the render thread was doing between the two nano times (a hitch frame). */
	public void logFrame(long startNanos, long endNanos) {
		List<StackTraceElement[]> picked = new ArrayList<>();
		synchronized (this) {
			for (int i = 0; i < RING; i++) {
				StackTraceElement[] st = stacks[i];
				if (st != null && times[i] >= startNanos && times[i] <= endNanos) {
					picked.add(st);
				}
			}
		}
		if (picked.size() < 2) {
			return;
		}
		int n = picked.size();
		// Heaviest path, outermost frame first.
		StringBuilder path = new StringBuilder();
		List<StackTraceElement[]> current = picked;
		List<String> steps = new ArrayList<>();
		for (int depth = 0; ; depth++) {
			Map<String, List<StackTraceElement[]>> byFrame = new HashMap<>();
			for (StackTraceElement[] st : current) {
				int idx = st.length - 1 - depth;
				if (idx < 0) {
					continue;
				}
				byFrame.computeIfAbsent(frameName(st[idx]), k -> new ArrayList<>()).add(st);
			}
			String best = null;
			int bestCount = 0;
			for (Map.Entry<String, List<StackTraceElement[]>> e : byFrame.entrySet()) {
				if (e.getValue().size() > bestCount) {
					bestCount = e.getValue().size();
					best = e.getKey();
				}
			}
			if (best == null || bestCount < Math.max(2, (int) Math.ceil(n * PATH_SHARE))) {
				break;
			}
			steps.add(String.format(Locale.ROOT, "%s[%d]", best, bestCount));
			current = byFrame.get(best);
		}
		int from = Math.max(0, steps.size() - PATH_FRAMES_SHOWN);
		for (int i = from; i < steps.size(); i++) {
			if (path.length() > 0) {
				path.append(" > ");
			}
			path.append(steps.get(i));
		}
		// Innermost interesting methods (skip JDK internals at the top of the stack).
		Map<String, Integer> leaves = new HashMap<>();
		for (StackTraceElement[] st : picked) {
			for (StackTraceElement e : st) {
				String c = e.getClassName();
				if (c.startsWith("java.") || c.startsWith("jdk.") || c.startsWith("sun.")) {
					continue;
				}
				leaves.merge(frameName(e), 1, Integer::sum);
				break;
			}
		}
		StringBuilder top = new StringBuilder();
		leaves.entrySet().stream()
			.sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
			.limit(5)
			.forEach(e -> top.append(top.length() > 0 ? ", " : "").append(e.getKey()).append('=').append(e.getValue()));
		ButterClientMod.LOGGER.info("[Butter]   samples={} path: {}", n, path);
		ButterClientMod.LOGGER.info("[Butter]   innermost: {}", top);
	}

	private static String frameName(StackTraceElement e) {
		String c = e.getClassName();
		int dot = c.lastIndexOf('.');
		return (dot >= 0 ? c.substring(dot + 1) : c) + "." + e.getMethodName();
	}
}
