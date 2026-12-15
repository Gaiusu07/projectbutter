package com.butter.opt.quality;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;

/**
 * Optional native smooth zoom controller with configurable FOV multiplier, transition
 * smoothness, and proportional mouse sensitivity scaling. Can be disabled completely in
 * {@link ButterConfig.QualitySettings#smoothZoomEnabled} when using dedicated zoom mods.
 */
public final class SmoothZoomController {
	private static final SmoothZoomController INSTANCE = new SmoothZoomController();

	private KeyMapping zoomKey;
	private double currentFovMultiplier = 1.0;
	private long lastFrameNanos = System.nanoTime();
	private boolean wasAtRest = true;
	private boolean fallbackTripped = false;

	private SmoothZoomController() {
	}

	public static SmoothZoomController getInstance() {
		return INSTANCE;
	}

	public void registerKeyBinding() {
		if (zoomKey != null) {
			return;
		}
		try {
			zoomKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
				"key.butter.zoom",
				InputConstants.Type.KEYBOARD,
				InputConstants.KEY_C,
				KeyMapping.Category.MISC
			));
		} catch (Throwable t) {
			fallbackTripped = true;
			ButterClientMod.LOGGER.warn("[Butter] Failed to register optional zoom keybinding; zoom disabled.", t);
		}
	}

	public boolean isZoomActive() {
		if (fallbackTripped || zoomKey == null) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.quality.smoothZoomEnabled) {
			return false;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.gui == null || mc.gui.screen() != null) {
			return false;
		}
		return zoomKey.isDown();
	}

	/** True while the view is zoomed in (also during the zoom-in and zoom-out animation): the hand is hidden then. */
	public boolean isZoomedIn() {
		return currentFovMultiplier < 0.995;
	}

	public float updateAndGetFovMultiplier() {
		ButterConfig config = ButterConfigManager.get();
		if (fallbackTripped || !config.quality.smoothZoomEnabled) {
			currentFovMultiplier = 1.0;
			wasAtRest = true;
			return 1.0f;
		}

		boolean active = isZoomActive();
		if (!active && currentFovMultiplier >= 0.9999) {
			currentFovMultiplier = 1.0;
			wasAtRest = true;
			return 1.0f;
		}

		long now = System.nanoTime();
		double dt = wasAtRest
			? (1.0 / 60.0)
			: Math.max(0.0001, Math.min(0.1, (now - lastFrameNanos) / 1_000_000_000.0));
		lastFrameNanos = now;
		wasAtRest = false;

		double target = active ? config.quality.zoomFovMultiplier : 1.0;
		double speed = 4.0 + config.quality.zoomSmoothness * 26.0;
		double blend = 1.0 - Math.exp(-speed * dt);
		currentFovMultiplier += (target - currentFovMultiplier) * blend;

		if (!active && Math.abs(currentFovMultiplier - 1.0) < 0.001) {
			currentFovMultiplier = 1.0;
			wasAtRest = true;
		}
		return (float) Math.max(0.05, Math.min(1.0, currentFovMultiplier));
	}

	public double getMouseSensitivityScale() {
		if (fallbackTripped) {
			return 1.0;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.quality.smoothZoomEnabled
			|| !config.quality.zoomReduceMouseSensitivity
			|| currentFovMultiplier >= 0.995) {
			return 1.0;
		}
		return Math.max(0.15, Math.min(1.0, currentFovMultiplier));
	}

	public void reset() {
		currentFovMultiplier = 1.0;
		lastFrameNanos = System.nanoTime();
		wasAtRest = true;
	}
}
