package com.butter.metrics;

import com.butter.core.ButterClientMod;
import com.butter.config.ButterConfigManager;
import com.butter.opt.pacing.FramePacingBudget;

/**
 * The benchmark's allocation report (per thread, per render phase and, through JFR sampling, per mod and code
 * location) for normal play: it starts when a world is joined and is written when it is left, to the log and to
 * config/butter-benchmarks/world-*-allocations.txt. Off by default; JFR sampling is throttled, so its cost is small.
 */
public final class WorldAllocationReport {
	private static AllocationProfiler.Session session;
	private static long startFrame;

	private WorldAllocationReport() {
	}

	public static void worldJoined() {
		if (session != null || !ButterConfigManager.get().general.worldAllocationReport) {
			return;
		}
		try {
			session = AllocationProfiler.getInstance().begin(true);
			startFrame = FramePacingBudget.getInstance().getFrameNumber();
		} catch (Throwable t) {
			session = null;
			ButterClientMod.LOGGER.debug("[Butter] World allocation report not started.", t);
		}
	}

	public static void worldLeft() {
		AllocationProfiler.Session s = session;
		session = null;
		if (s == null) {
			return;
		}
		try {
			int frames = (int) Math.max(0L, FramePacingBudget.getInstance().getFrameNumber() - startFrame);
			String name = "world-" + java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
			String text = AllocationProfiler.getInstance().finish(s, frames, name);
			for (String line : text.split("\n")) {
				if (!line.isBlank()) {
					ButterClientMod.LOGGER.info("[Butter] {}", line);
				}
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] World allocation report failed.", t);
		}
	}
}
