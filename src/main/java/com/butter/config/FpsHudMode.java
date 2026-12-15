package com.butter.config;

import net.minecraft.network.chat.Component;

/**
 * Display modes for Butter's lightweight in-game FPS HUD overlay.
 */
public enum FpsHudMode {
	OFF("butter.fps_hud.mode.off", "butter.fps_hud.mode.off.desc"),
	SIMPLE("butter.fps_hud.mode.simple", "butter.fps_hud.mode.simple.desc"),
	DETAILED("butter.fps_hud.mode.detailed", "butter.fps_hud.mode.detailed.desc");

	private final String translationKey;
	private final String descriptionKey;

	FpsHudMode(String translationKey, String descriptionKey) {
		this.translationKey = translationKey;
		this.descriptionKey = descriptionKey;
	}

	public Component getDisplayNameComponent() {
		return Component.translatable(translationKey);
	}

	public Component getDescriptionComponent() {
		return Component.translatable(descriptionKey);
	}

	public FpsHudMode next() {
		FpsHudMode[] values = values();
		return values[(ordinal() + 1) % values.length];
	}
}
