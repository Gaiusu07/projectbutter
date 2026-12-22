package com.butter.learning;

import net.minecraft.network.chat.Component;

/**
 * Small, safe setting changes that {@link WorldPatternLearner} tries. World memories are saved by position in this list,
 * so new entries go at the end and none is removed. None may change what is seen: trying it out would make things
 * appear and vanish in front of a player who is standing still.
 */
public enum LearningAction {
	BASELINE("baseline", 0, 1.00, 0.0, 0),
	TIGHT_ENVELOPE("tight_envelope", 1, 0.90, 0.15, 0),
	OPEN_HORIZON("open_horizon", 0, 1.05, -0.10, 1),
	FAST_TURN_SMOOTH("fast_turn_smooth", 0, 0.95, 0.20, 0),
	HEAVY_BASE_MACHINES("heavy_base_machines", 2, 0.80, 0.30, -1),
	BALANCED_BOOST("balanced_boost", 1, 0.92, 0.10, 0),
	TRANSLUCENCY_RELIEF("translucency_relief", 1, 0.92, 0.45, -1),
	CHUNK_GPU_SMOOTH("chunk_gpu_smooth", 1, 0.88, 0.25, -1);

	private final String translationKey;
	private final int debounceTicksDelta;
	private final double particleBudgetMultiplier;
	private final double translucencyThresholdDelta;
	private final int chunkUploadCapDelta;

	LearningAction(
		String name,
		int debounceTicksDelta,
		double particleBudgetMultiplier,
		double translucencyThresholdDelta,
		int chunkUploadCapDelta
	) {
		this.translationKey = "butter.learning.action." + name;
		this.debounceTicksDelta = debounceTicksDelta;
		this.particleBudgetMultiplier = particleBudgetMultiplier;
		this.translucencyThresholdDelta = translucencyThresholdDelta;
		this.chunkUploadCapDelta = chunkUploadCapDelta;
	}

	public Component getDisplayNameComponent() {
		return Component.translatable(translationKey);
	}

	public int debounceTicksDelta() {
		return debounceTicksDelta;
	}

	public double particleBudgetMultiplier() {
		return particleBudgetMultiplier;
	}

	public double translucencyThresholdDelta() {
		return translucencyThresholdDelta;
	}

	public int chunkUploadCapDelta() {
		return chunkUploadCapDelta;
	}
}
