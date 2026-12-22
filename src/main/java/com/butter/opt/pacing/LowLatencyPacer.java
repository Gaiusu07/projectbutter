package com.butter.opt.pacing;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.opt.visibility.occlusion.GpuLimitMonitor;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import java.util.OptionalLong;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.client.Minecraft;

/**
 * Low latency mode: fewer frames waiting in line between the mouse and the screen.
 *
 * <p>Vanilla lets the CPU start a frame while the GPU is still drawing the one before, and reads the mouse at that
 * start. When the GPU is the limit, a frame's input then waits behind a whole frame of GPU work. Here the next frame
 * starts later, just in time for its work to reach the GPU when the GPU runs out of work: the GPU stays busy, but the
 * mouse is read about one GPU frame later, closer to when the picture is drawn. The start is planned from the last
 * frames' CPU time (start to submit) and GPU time (timestamps around the frame); if the GPU finishes early the wait
 * ends at once. When the CPU is the limit nothing waits.
 *
 * <p>With VSync on, frames are also held just under the screen's refresh rate, so finished frames never pile up
 * waiting for the screen (that line can hold two frames). Deviation from vanilla, opt-in: on screens without
 * G-Sync/FreeSync a frame repeats now and then.
 *
 * <p>Render thread only.
 */
public final class LowLatencyPacer {
	private static final int RING = 4;
	/** Arrive this much before the GPU runs dry, for the CPU time of a frame varying. */
	private static final long MARGIN_NS = 300_000L;
	private static final long MAX_WAIT_NS = 50_000_000L;
	/** Sleeps are short, so one that overshoots costs little; the GPU is checked between them. */
	private static final long SLICE_NS = 500_000L;
	/** With VSync on, frames are held to this share of the refresh rate. */
	private static final double VSYNC_CAP_SHARE = 0.985;

	private static GpuQueryPool pool;
	private static boolean failed;
	private static final boolean[] started = new boolean[RING];
	private static final boolean[] ended = new boolean[RING];
	private static long frame;
	private static double tickNs;

	/** Read by the benchmark. */
	public static double gpuNs;
	public static double cpuNs;
	private static long frameStartNs;
	private static long submitNs;
	/** When the GPU is expected to finish the last submitted frame. */
	private static long doneEstNs;
	private static GpuFence fence;
	private static boolean active;
	private static boolean frameOpen;

	/** How far a short sleep overshoots on this machine, measured; the last stretch of a wait is spun instead. */
	private static double overshootNs = 1_000_000;
	private static long capNextNs;
	private static long refreshCheckNs;
	private static float refreshHz;

	/** Waits counted for the benchmark: how many frames waited, and for how long in all. */
	public static long waits;
	public static long waitedNs;

	private LowLatencyPacer() {
	}

	private static boolean enabled() {
		ButterConfig config = ButterConfigManager.get();
		return !failed && config.general.modEnabled && config.pacing.lowLatency;
	}

	/** Before the frame's input is read. */
	public static void onFrameStart() {
		if (!enabled()) {
			if (active) {
				reset();
			}
			return;
		}
		try {
			active = true;
			readGpuTimes();
			long now = System.nanoTime();
			if (fence != null && gpuNs > 0) {
				long target = doneEstNs - (long) cpuNs - MARGIN_NS;
				if (target > now) {
					waitForGpu(Math.min(target, now + MAX_WAIT_NS));
				}
			}
			capToRefresh();
			frameStartNs = System.nanoTime();
			int slot = (int) (frame % RING);
			CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
			if (pool == null) {
				pool = RenderSystem.getDevice().createTimestampQueryPool(RING * 2);
				tickNs = RenderSystem.getDevice().getDeviceInfo().timestampPeriod();
			}
			encoder.writeTimestamp(pool, slot * 2);
			started[slot] = true;
			ended[slot] = false;
			frameOpen = true;
		} catch (Throwable t) {
			fail(t);
		}
	}

	/** Right before the frame's commands go to the GPU. */
	public static void onBeforeSubmit(CommandEncoder encoder) {
		if (!active || !frameOpen) {
			return;
		}
		try {
			int slot = (int) (frame % RING);
			encoder.writeTimestamp(pool, slot * 2 + 1);
			ended[slot] = true;
			if (fence != null) {
				fence.close();
			}
			fence = encoder.createFence();
			submitNs = System.nanoTime();
			// Rises at once, falls slowly: a slow frame (a game tick) makes the next start earlier, never later.
			double cpu = submitNs - frameStartNs;
			cpuNs = Math.max(cpu, cpuNs * 0.9 + cpu * 0.1);
		} catch (Throwable t) {
			fail(t);
		}
	}

	/**
	 * After the submit returned. Vanilla's submit waits there for the frame before the last one, so when the GPU is
	 * the limit this moment is when that frame finished, and the GPU starts this one's work.
	 */
	public static void onAfterSubmit() {
		if (!active || !frameOpen) {
			return;
		}
		frameOpen = false;
		frame++;
		doneEstNs = System.nanoTime() + (long) gpuNs;
	}

	private static void waitForGpu(long target) {
		long start = System.nanoTime();
		sleepUntil(target, true);
		waits++;
		long waited = System.nanoTime() - start;
		waitedNs += waited;
		GpuLimitMonitor.getInstance().onWait(waited);
	}

	/** Until {@code target}, or until the GPU finished the last frame when {@code untilGpuDone}. */
	private static void sleepUntil(long target, boolean untilGpuDone) {
		while (true) {
			if (untilGpuDone && fence.awaitCompletion(0)) {
				return;
			}
			long now = System.nanoTime();
			long left = target - now;
			if (left <= 0) {
				return;
			}
			long spin = (long) Math.min(2_000_000, overshootNs * 1.5 + 100_000);
			if (left > spin) {
				long ask = Math.min(left - spin, SLICE_NS);
				LockSupport.parkNanos(ask);
				long over = System.nanoTime() - now - ask;
				overshootNs = overshootNs * 0.9 + Math.max(0, over) * 0.1;
			} else {
				Thread.onSpinWait();
			}
		}
	}

	private static void capToRefresh() {
		Minecraft mc = Minecraft.getInstance();
		if (!mc.options.enableVsync().get()) {
			capNextNs = 0;
			return;
		}
		long now = System.nanoTime();
		if (now - refreshCheckNs > 1_000_000_000L) {
			refreshCheckNs = now;
			refreshHz = mc.getWindow().getActiveVideoMode().getRefreshRate();
		}
		if (refreshHz < 30) {
			return;
		}
		long period = (long) (1e9 / (refreshHz * VSYNC_CAP_SHARE));
		// A frame up to two periods late is made up by the next ones, so the average stays on the cap.
		if (capNextNs == 0 || now - capNextNs > 2 * period) {
			capNextNs = now;
		}
		long target = capNextNs;
		capNextNs += period;
		sleepUntil(target, false);
	}

	/** GPU time of finished frames, from their two timestamps; frames still on the GPU are read later. */
	private static void readGpuTimes() {
		if (pool == null) {
			return;
		}
		for (int back = 1; back < RING; back++) {
			int slot = (int) ((frame - back) % RING);
			if (frame - back < 0 || !started[slot] || !ended[slot]) {
				continue;
			}
			OptionalLong[] values = pool.getValues(slot * 2, 2);
			if (values[0].isEmpty() || values[1].isEmpty()) {
				continue;
			}
			started[slot] = false;
			double gpu = (values[1].getAsLong() - values[0].getAsLong()) * tickNs;
			if (gpu > 0 && gpu < 1e9) {
				gpuNs = gpuNs == 0 ? gpu : gpuNs * 0.75 + gpu * 0.25;
			}
		}
		// A slot about to be reused that never got both stamps is dropped.
		int next = (int) (frame % RING);
		started[next] = false;
		ended[next] = false;
	}

	private static void reset() {
		active = false;
		frameOpen = false;
		if (fence != null) {
			fence.close();
			fence = null;
		}
		gpuNs = 0;
		cpuNs = 0;
		capNextNs = 0;
		java.util.Arrays.fill(started, false);
		java.util.Arrays.fill(ended, false);
	}

	private static void fail(Throwable t) {
		failed = true;
		ButterClientMod.LOGGER.warn("[Butter] Low latency mode turned off for this session.", t);
		try {
			reset();
		} catch (Throwable ignored) {
		}
	}
}
