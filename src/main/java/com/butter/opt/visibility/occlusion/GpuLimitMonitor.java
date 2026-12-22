package com.butter.opt.visibility.occlusion;

import com.mojang.blaze3d.platform.Monitor;
import net.minecraft.client.Minecraft;

/**
 * Tells whether the GPU is what limits the frame rate, so work that saves GPU time at the cost of render thread
 * time is only done when it pays off.
 *
 * <p>When it submits a frame, the game waits for the GPU if that is two frames behind. That wait, as a share of
 * the time between frames, is close to zero while the render thread is the limit and grows as the GPU falls
 * behind. Only a clock read around the wait: nothing is added to the GPU's work.
 */
public final class GpuLimitMonitor {
	private static final GpuLimitMonitor INSTANCE = new GpuLimitMonitor();
	private static final long WINDOW_NANOS = 500_000_000L;
	private static final int MIN_FRAMES = 5;
	/** Share of the frame spent waiting from which the GPU is the limit, and below which it no longer is. */
	private static final double LIMITED_FROM = 0.25;
	private static final double FREE_BELOW = 0.10;
	private static final int WINDOWS_TO_LIMIT = 2;
	private static final int WINDOWS_TO_FREE = 6;
	private static final int MAX_WINDOWS_TO_FREE = 120;
	/** Limited again within this long after being free: what it turned on is what freed it, so hold on longer. */
	private static final long FLAP_NANOS = 30_000_000_000L;
	/** With V-Sync, waits up to the screen's refresh are the screen's, not the GPU's. */
	private static final double VSYNC_REACHED = 0.95;

	private long windowStart;
	private int frames;
	private long waitNanos;
	private int streak;
	private int windowsToFree = WINDOWS_TO_FREE;
	private long freedAt;
	private boolean everFreed;
	private boolean limited;
	private double waitShare;

	private GpuLimitMonitor() {
	}

	public static GpuLimitMonitor getInstance() {
		return INSTANCE;
	}

	public boolean isGpuLimited() {
		return limited;
	}

	/** Share of the last window the render thread spent waiting for the GPU. */
	public double waitShare() {
		return waitShare;
	}

	/** Render thread: waited this long for the GPU somewhere other than the submit, as low latency mode does. */
	public void onWait(long waitedNanos) {
		waitNanos += waitedNanos;
	}

	/** Render thread: a frame was submitted after waiting this long for the GPU. */
	public void onSubmit(long waitedNanos) {
		long now = System.nanoTime();
		if (windowStart == 0L) {
			windowStart = now;
			return;
		}
		frames++;
		waitNanos += waitedNanos;
		long elapsed = now - windowStart;
		if (elapsed < WINDOW_NANOS) {
			return;
		}
		if (frames >= MIN_FRAMES) {
			waitShare = (double) waitNanos / elapsed;
			evaluate(now, frames * 1.0e9 / elapsed);
		}
		windowStart = now;
		frames = 0;
		waitNanos = 0L;
	}

	private void evaluate(long now, double fps) {
		boolean held = heldByVsync(fps);
		boolean towardsChange = limited ? held || waitShare < FREE_BELOW : !held && waitShare >= LIMITED_FROM;
		streak = towardsChange ? streak + 1 : 0;
		if (streak < (limited ? windowsToFree : WINDOWS_TO_LIMIT)) {
			return;
		}
		streak = 0;
		limited = !limited;
		if (!limited) {
			freedAt = now;
			everFreed = true;
		} else if (everFreed) {
			windowsToFree = now - freedAt < FLAP_NANOS ? Math.min(windowsToFree * 2, MAX_WINDOWS_TO_FREE) : WINDOWS_TO_FREE;
		}
	}

	private static boolean heldByVsync(double fps) {
		Minecraft mc = Minecraft.getInstance();
		if (!mc.options.enableVsync().get()) {
			return false;
		}
		Monitor monitor = mc.getWindow().findBestMonitor();
		return monitor != null && fps >= monitor.currentMode().getRefreshRate() * VSYNC_REACHED;
	}
}
