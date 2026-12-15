package com.butter.learning;

import com.butter.config.LearningAggressiveness;

/**
 * Immutable runtime parameter offsets produced by {@link WorldPatternLearner}.
 * <p>
 * Adjustments are applied dynamically on top of {@code ButterConfig} values without
 * overwriting the player's saved configuration file.
 */
public final class LearnedRuntimeAdjustments {
	public static final LearnedRuntimeAdjustments NEUTRAL =
		new LearnedRuntimeAdjustments(LearningAction.BASELINE, 0, 0, 0.0, 0, 0, 1.0, 0.0, 0, 0);

	private final LearningAction action;
	private final int belowRangeDelta;
	private final int aboveRangeDelta;
	private final double hysteresisDelta;
	private final int debounceTicksDelta;
	private final int blockEntityDistanceDelta;
	private final double particleBudgetMultiplier;
	private final double translucencyThresholdDelta;
	private final int offscreenAnimationDivisorDelta;
	private final int chunkUploadCapDelta;

	private LearnedRuntimeAdjustments(
		LearningAction action,
		int belowRangeDelta,
		int aboveRangeDelta,
		double hysteresisDelta,
		int debounceTicksDelta,
		int blockEntityDistanceDelta,
		double particleBudgetMultiplier,
		double translucencyThresholdDelta,
		int offscreenAnimationDivisorDelta,
		int chunkUploadCapDelta
	) {
		this.action = action;
		this.belowRangeDelta = belowRangeDelta;
		this.aboveRangeDelta = aboveRangeDelta;
		this.hysteresisDelta = hysteresisDelta;
		this.debounceTicksDelta = debounceTicksDelta;
		this.blockEntityDistanceDelta = blockEntityDistanceDelta;
		this.particleBudgetMultiplier = particleBudgetMultiplier;
		this.translucencyThresholdDelta = translucencyThresholdDelta;
		this.offscreenAnimationDivisorDelta = offscreenAnimationDivisorDelta;
		this.chunkUploadCapDelta = chunkUploadCapDelta;
	}

	public static LearnedRuntimeAdjustments fromAction(
		LearningAction action,
		LearningAggressiveness aggressiveness
	) {
		if (action == null || action == LearningAction.BASELINE) {
			return NEUTRAL;
		}
		double scale = aggressiveness != null ? aggressiveness.getAdjustmentScale() : 0.75;
		int below = (int) Math.round(action.belowRangeDelta() * scale);
		int above = (int) Math.round(action.aboveRangeDelta() * scale);
		double hyst = action.hysteresisDelta() * scale;
		int debounce = (int) Math.round(action.debounceTicksDelta() * scale);
		int beDist = (int) Math.round(action.blockEntityDistanceDelta() * scale);
		double particleMult = 1.0 + (action.particleBudgetMultiplier() - 1.0) * scale;
		particleMult = Math.max(0.70, Math.min(1.15, particleMult));
		double translucencyDelta = action.translucencyThresholdDelta() * scale;
		int animDivisorDelta = (int) Math.round(action.offscreenAnimationDivisorDelta() * scale);
		int chunkUploadDelta = (int) Math.round(action.chunkUploadCapDelta() * scale);
		return new LearnedRuntimeAdjustments(
			action,
			below,
			above,
			hyst,
			debounce,
			beDist,
			particleMult,
			translucencyDelta,
			animDivisorDelta,
			chunkUploadDelta
		);
	}

	public LearningAction action() {
		return action;
	}

	public int resolveBelowCameraRange(int configured) {
		return clampInt(configured + belowRangeDelta, 0, 128);
	}

	public int resolveAboveCameraRange(int configured) {
		return clampInt(configured + aboveRangeDelta, 4, 128);
	}

	public double resolveHysteresisSensitivity(double configured) {
		return clampDouble(configured + hysteresisDelta, 0.05, 1.00);
	}

	public int resolveVisualRebuildDebounceTicks(int configured) {
		return clampInt(configured + debounceTicksDelta, 1, 10);
	}

	public int resolveBlockEntityRenderDistance(int configured) {
		// The floor never lifts a distance the user set lower themselves.
		return clampInt(configured + blockEntityDistanceDelta, Math.min(24, configured), 256);
	}

	public double resolveParticleBudgetMultiplier() {
		return particleBudgetMultiplier;
	}

	public double resolveTranslucencySortThreshold(double configured) {
		return clampDouble(configured + translucencyThresholdDelta, 0.1, 4.0);
	}

	/**
	 * Adjusts the offscreen texture animation tick divisor without overriding an explicit pause (0).
	 */
	public int resolveOffscreenAnimationDivisor(int configured) {
		if (configured <= 0) {
			return 0;
		}
		return clampInt(configured + offscreenAnimationDivisorDelta, 1, 16);
	}

	public int resolveMaxChunkUploadsPerFrame(int configured) {
		return clampInt(configured + chunkUploadCapDelta, 1, 16);
	}

	private static int clampInt(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}

	private static double clampDouble(double value, double min, double max) {
		return Math.max(min, Math.min(max, value));
	}
}
