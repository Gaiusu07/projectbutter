package com.butter.opt.pacing;

import com.butter.config.ButterConfigManager;
import java.util.Locale;

/**
 * Client light work per frame ({@code ClientLevel.update}): applying light data that arrived with chunks
 * (one queued task per chunk: copy every section's light, mark the section status, ask for rebuilds) and
 * propagating light changes.
 *
 * <p>Vanilla applies at least {@code max(10, queue/10)} queued tasks per frame and, once 1000 or more are
 * waiting (joining a world, teleporting, flying fast), all of them in the same frame. In a tall world each
 * task covers every section of the column, so that frame can take hundreds of milliseconds. Butter keeps
 * vanilla's order and its minimum of 10 tasks per frame, but stops once the frame has spent its light
 * budget, so the same work is spread over the following frames instead.
 */
public final class ClientLightBudget {
	private static final int MIN_TASKS = 10;
	private static final long BUDGET_NANOS = 3_000_000L;
	private static final long BACKLOG_BUDGET_NANOS = 8_000_000L;

	private static long frames;
	private static long pollNanos;
	private static long runNanos;
	private static long maxFrameNanos;
	private static long tasks;
	private static long deferredFrames;

	private ClientLightBudget() {
	}

	/** When a block last changed on the client ({@link System#nanoTime}); render thread. */
	private static long blockChangeNanos = Long.MIN_VALUE;

	/** A block changed: its light, and the meshes that show it, should not wait. */
	public static void onBlockChanged() {
		blockChangeNanos = System.nanoTime();
	}

	public static long lastBlockChangeNanos() {
		return blockChangeNanos;
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.pacing.clientLightUpdateBudget;
	}

	/** How many queued tasks vanilla would run this frame. */
	public static int vanillaCount(int size) {
		return size < 1000 ? Math.max(MIN_TASKS, size / 10) : size;
	}

	/** Whether to stop after {@code done} tasks that took {@code elapsed} so far, with {@code size} queued at the start. */
	public static boolean shouldStop(int done, long elapsed, int size) {
		return done >= MIN_TASKS && elapsed >= (size >= 1000 ? BACKLOG_BUDGET_NANOS : BUDGET_NANOS);
	}

	public static void recordPoll(long nanos, int ran, boolean deferred) {
		pollNanos += nanos;
		tasks += ran;
		if (deferred) {
			deferredFrames++;
		}
	}

	public static void recordRun(long pollPart, long nanos) {
		frames++;
		runNanos += nanos;
		maxFrameNanos = Math.max(maxFrameNanos, pollPart + nanos);
	}

	/** World-exit line, or null when no light work was timed. */
	public static String takeSummary() {
		if (frames == 0) {
			return null;
		}
		String s = String.format(Locale.ROOT,
			"[Butter] Client light per frame: %.3f ms applying chunk light (%d tasks), %.3f ms propagating, worst frame %.1f ms; %d frames left work for the next",
			pollNanos / 1e6 / frames, tasks, runNanos / 1e6 / frames, maxFrameNanos / 1e6, deferredFrames);
		frames = 0;
		pollNanos = 0;
		runNanos = 0;
		maxFrameNanos = 0;
		tasks = 0;
		deferredFrames = 0;
		return s;
	}
}
