package com.butter.config;

import net.minecraft.network.chat.Component;

/**
 * Built-in optimization presets plus custom manual mode.
 */
public enum ButterProfile {
	CONSERVATIVE("Conservative", "butter.profile.conservative"),
	BALANCED("Balanced", "butter.profile.balanced"),
	AGGRESSIVE("Aggressive", "butter.profile.aggressive"),
	CUSTOM("Custom", "butter.profile.custom");

	private final String displayName;
	private final String translationKey;

	ButterProfile(String displayName, String translationKey) {
		this.displayName = displayName;
		this.translationKey = translationKey;
	}

	/** For the log and the benchmark reports; the menu shows {@link #getDisplayNameComponent()}. */
	public String getDisplayName() {
		return displayName;
	}

	public Component getDisplayNameComponent() {
		return Component.translatable(translationKey);
	}

	public Component getDescriptionComponent() {
		return Component.translatable(translationKey + ".desc");
	}
}
