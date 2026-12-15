package com.butter.learning;

import net.minecraft.network.chat.Component;

/**
 * Safe discrete parameter-tuning actions evaluated by {@link WorldPatternLearner}.
 */
public enum LearningAction {
	BASELINE("Baseline (Configuração do Usuário)", "butter.learning.action.baseline", 0, 0, 0.0, 0, 0, 1.00, 0.0, 0, 0),
	TIGHT_ENVELOPE("Envelope Compacto (Caverna/Base)", "butter.learning.action.tight_envelope", -2, -8, -0.04, 1, -8, 0.90, 0.15, 2, 0),
	OPEN_HORIZON("Horizonte Aberto (Exterior)", "butter.learning.action.open_horizon", 4, 12, 0.04, 0, 8, 1.05, -0.10, -1, 1),
	FAST_TURN_SMOOTH("Giro Rápido + Histerese", "butter.learning.action.fast_turn_smooth", 0, 4, 0.14, 0, 0, 0.95, 0.20, 2, 0),
	HEAVY_BASE_MACHINES("Base Pesada (Máquinas/Tubos)", "butter.learning.action.heavy_base_machines", -2, -4, 0.0, 2, -16, 0.80, 0.30, 4, -1),
	BALANCED_BOOST("Ajuste Suave Equilibrado", "butter.learning.action.balanced_boost", -1, -2, 0.02, 1, -4, 0.92, 0.10, 1, 0),
	TRANSLUCENCY_RELIEF("Alívio Translúcido & Texturas", "butter.learning.action.translucency_relief", -1, -4, 0.04, 1, -4, 0.92, 0.45, 4, -1),
	CHUNK_GPU_SMOOTH("Suavização GPU & Chunks", "butter.learning.action.chunk_gpu_smooth", -1, -2, 0.02, 1, -8, 0.88, 0.25, 2, -1);

	private final String displayName;
	private final String translationKey;
	private final int belowRangeDelta;
	private final int aboveRangeDelta;
	private final double hysteresisDelta;
	private final int debounceTicksDelta;
	private final int blockEntityDistanceDelta;
	private final double particleBudgetMultiplier;
	private final double translucencyThresholdDelta;
	private final int offscreenAnimationDivisorDelta;
	private final int chunkUploadCapDelta;

	LearningAction(
		String displayName,
		String translationKey,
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
		this.displayName = displayName;
		this.translationKey = translationKey;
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

	public String getDisplayName() {
		return displayName;
	}

	public Component getDisplayNameComponent() {
		return Component.translatable(translationKey);
	}

	public int belowRangeDelta() {
		return belowRangeDelta;
	}

	public int aboveRangeDelta() {
		return aboveRangeDelta;
	}

	public double hysteresisDelta() {
		return hysteresisDelta;
	}

	public int debounceTicksDelta() {
		return debounceTicksDelta;
	}

	public int blockEntityDistanceDelta() {
		return blockEntityDistanceDelta;
	}

	public double particleBudgetMultiplier() {
		return particleBudgetMultiplier;
	}

	public double translucencyThresholdDelta() {
		return translucencyThresholdDelta;
	}

	public int offscreenAnimationDivisorDelta() {
		return offscreenAnimationDivisorDelta;
	}

	public int chunkUploadCapDelta() {
		return chunkUploadCapDelta;
	}
}
