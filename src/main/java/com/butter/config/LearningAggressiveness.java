package com.butter.config;

import net.minecraft.network.chat.Component;

/**
 * Controls exploration rate and adjustment amplitude of Butter's local reinforcement learner.
 */
public enum LearningAggressiveness {
	LOW(0.50, 0.08, "butter.aggressiveness.low"),
	MEDIUM(0.75, 0.14, "butter.aggressiveness.medium"),
	HIGH(1.00, 0.22, "butter.aggressiveness.high");

	private final double adjustmentScale;
	private final double initialEpsilon;
	private final String translationKey;

	LearningAggressiveness(double adjustmentScale, double initialEpsilon, String translationKey) {
		this.adjustmentScale = adjustmentScale;
		this.initialEpsilon = initialEpsilon;
		this.translationKey = translationKey;
	}

	public double getAdjustmentScale() {
		return adjustmentScale;
	}

	public double getInitialEpsilon() {
		return initialEpsilon;
	}

	public Component getDisplayNameComponent() {
		return Component.translatable(translationKey);
	}

	public Component getDescriptionComponent() {
		return Component.translatable(translationKey + ".desc");
	}

	public LearningAggressiveness next() {
		LearningAggressiveness[] values = values();
		return values[(ordinal() + 1) % values.length];
	}
}
