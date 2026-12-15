package com.butter.config;

import net.minecraft.network.chat.Component;

/**
 * Screen corner anchors for Butter's in-game FPS HUD overlay.
 */
public enum FpsHudPosition {
	TOP_LEFT("butter.fps_hud.pos.top_left"),
	TOP_RIGHT("butter.fps_hud.pos.top_right"),
	BOTTOM_LEFT("butter.fps_hud.pos.bottom_left"),
	BOTTOM_RIGHT("butter.fps_hud.pos.bottom_right");

	private final String translationKey;

	FpsHudPosition(String translationKey) {
		this.translationKey = translationKey;
	}

	public Component getDisplayNameComponent() {
		return Component.translatable(translationKey);
	}

	public FpsHudPosition next() {
		FpsHudPosition[] values = values();
		return values[(ordinal() + 1) % values.length];
	}
}
