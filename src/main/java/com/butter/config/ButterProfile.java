package com.butter.config;

import net.minecraft.network.chat.Component;

/**
 * Built-in optimization presets plus custom manual mode.
 */
public enum ButterProfile {
	CONSERVATIVE("Conservador", "Foco em estabilidade máxima e compatibilidade visual.",
		"butter.profile.conservative", "butter.profile.conservative.desc"),
	BALANCED("Balanceado", "Equilíbrio recomendado entre ganho de FPS e fidelidade visual.",
		"butter.profile.balanced", "butter.profile.balanced.desc"),
	AGGRESSIVE("Agressivo", "Máximo desempenho para cenários pesados e modpacks.",
		"butter.profile.aggressive", "butter.profile.aggressive.desc"),
	CUSTOM("Personalizado", "Configuração ajustada manualmente.",
		"butter.profile.custom", "butter.profile.custom.desc");

	private final String displayName;
	private final String description;
	private final String translationKey;
	private final String descriptionKey;

	ButterProfile(String displayName, String description, String translationKey, String descriptionKey) {
		this.displayName = displayName;
		this.description = description;
		this.translationKey = translationKey;
		this.descriptionKey = descriptionKey;
	}

	public String getDisplayName() {
		return displayName;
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
}
