package com.butter.config;

import net.minecraft.network.chat.Component;

/**
 * Controls exploration rate and adjustment amplitude of Butter's local reinforcement learner.
 */
public enum LearningAggressiveness {
	LOW("Baixa", 0.50, 0.08, "Ajustes conservadores com baixa exploração.",
		"butter.aggressiveness.low", "butter.aggressiveness.low.desc"),
	MEDIUM("Média", 0.75, 0.14, "Equilíbrio entre exploração e estabilidade.",
		"butter.aggressiveness.medium", "butter.aggressiveness.medium.desc"),
	HIGH("Alta", 1.00, 0.22, "Exploração mais rápida e ajustes mais expressivos.",
		"butter.aggressiveness.high", "butter.aggressiveness.high.desc");

	private final String displayName;
	private final double adjustmentScale;
	private final double initialEpsilon;
	private final String description;
	private final String translationKey;
	private final String descriptionKey;

	LearningAggressiveness(
		String displayName,
		double adjustmentScale,
		double initialEpsilon,
		String description,
		String translationKey,
		String descriptionKey
	) {
		this.displayName = displayName;
		this.adjustmentScale = adjustmentScale;
		this.initialEpsilon = initialEpsilon;
		this.description = description;
		this.translationKey = translationKey;
		this.descriptionKey = descriptionKey;
	}

	public String getDisplayName() {
		return displayName;
	}

	public double getAdjustmentScale() {
		return adjustmentScale;
	}

	public double getInitialEpsilon() {
		return initialEpsilon;
	}

	public String getDescription() {
		return description;
	}

	public Component getDisplayNameComponent() {
		return Component.translatable(translationKey);
	}

	public Component getDescriptionComponent() {
		return Component.translatable(descriptionKey);
	}

	public LearningAggressiveness next() {
		LearningAggressiveness[] values = values();
		return values[(ordinal() + 1) % values.length];
	}
}
