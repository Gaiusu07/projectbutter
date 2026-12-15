package com.butter.opt.pacing;

/**
 * Adaptive budget for {@code ClientLevel.animateTick}, the per-tick random sampling of nearby
 * blocks (667 × 2 positions) that drives ambient block effects: torch smoke, falling leaves,
 * drips, spore particles, and every modded block's {@code animateTick}.
 *
 * <p>When the sampling takes longer than {@link #TARGET_NANOS}, the fraction of samples taken is
 * lowered (down to {@link #MIN_FRACTION}); when it is cheap again, it climbs back to all of them.
 * Only ambient effect density changes; nothing gameplay-related runs in {@code animateTick}.
 */
public final class AnimateTickBudget {
	private static final AnimateTickBudget INSTANCE = new AnimateTickBudget();
	private static final long TARGET_NANOS = 800_000L;
	private static final double MIN_FRACTION = 0.35;
	/** Smoothing of the per-sample cost estimate. */
	private static final double EMA_ALPHA = 0.2;

	private double fraction = 1.0;
	private double nanosPerSampleEma = 0.0;
	private double accumulator = 0.0;
	private int samplesThisTick = 0;
	private long tickStartNanos = 0L;
	private long skippedSamples = 0L;

	private AnimateTickBudget() {
	}

	public static AnimateTickBudget getInstance() {
		return INSTANCE;
	}

	public long getSkippedSamples() {
		return skippedSamples;
	}

	/** Render thread, at the start of {@code animateTick}. */
	public void beginTick() {
		samplesThisTick = 0;
		accumulator = 0.0;
		tickStartNanos = System.nanoTime();
	}

	/** Render thread, per sample: whether to run this {@code doAnimateTick} call. */
	public boolean shouldSample() {
		if (fraction >= 1.0 || !FramePacingBudget.getInstance().isEnabled()) {
			samplesThisTick++;
			return true;
		}
		accumulator += fraction;
		if (accumulator >= 1.0) {
			accumulator -= 1.0;
			samplesThisTick++;
			return true;
		}
		skippedSamples++;
		return false;
	}

	/** Render thread, at the end of {@code animateTick}: re-derives the fraction from the measured cost. */
	public void endTick() {
		if (samplesThisTick <= 0) {
			return;
		}
		double perSample = (System.nanoTime() - tickStartNanos) / (double) samplesThisTick;
		nanosPerSampleEma = nanosPerSampleEma <= 0.0
			? perSample
			: nanosPerSampleEma + EMA_ALPHA * (perSample - nanosPerSampleEma);
		// Vanilla takes 1334 samples per tick; aim for TARGET_NANOS across all of them.
		double wanted = TARGET_NANOS / (nanosPerSampleEma * 1334.0);
		fraction = Math.max(MIN_FRACTION, Math.min(1.0, wanted));
	}
}
