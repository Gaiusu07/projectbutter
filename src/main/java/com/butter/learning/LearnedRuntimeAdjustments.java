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
		new LearnedRuntimeAdjustments(LearningAction.BASELINE, 0, 1.0, 0.0, 0);

	private final LearningAction action;
	private final int debounceTicksDelta;
	private final double particleBudgetMultiplier;
	private final double translucencyThresholdDelta;
	private final int chunkUploadCapDelta;

	private LearnedRuntimeAdjustments(
		LearningAction action,
		int debounceTicksDelta,
		double particleBudgetMultiplier,
		double translucencyThresholdDelta,
		int chunkUploadCapDelta
	) {
		this.action = action;
		this.debounceTicksDelta = debounceTicksDelta;
		this.particleBudgetMultiplier = particleBudgetMultiplier;
		this.translucencyThresholdDelta = translucencyThresholdDelta;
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
		double particleMult = 1.0 + (action.particleBudgetMultiplier() - 1.0) * scale;
		return new LearnedRuntimeAdjustments(
			action,
			(int) Math.round(action.debounceTicksDelta() * scale),
			clampDouble(particleMult, 0.70, 1.15),
			action.translucencyThresholdDelta() * scale,
			(int) Math.round(action.chunkUploadCapDelta() * scale)
		);
	}

	public LearningAction action() {
		return action;
	}

	public int resolveVisualRebuildDebounceTicks(int configured) {
		return clampInt(configured + debounceTicksDelta, 1, 10);
	}

	public double resolveParticleBudgetMultiplier() {
		return particleBudgetMultiplier;
	}

	public double resolveTranslucencySortThreshold(double configured) {
		return clampDouble(configured + translucencyThresholdDelta, 0.1, 4.0);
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
