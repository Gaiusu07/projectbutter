package com.butter.ui;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.config.FpsHudMode;
import com.butter.config.FpsHudPosition;
import com.butter.core.ButterClientMod;
import com.butter.metrics.ButterMetrics;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

/**
 * Lightweight in-game FPS HUD overlay supporting Simple FPS and Detailed (FPS / Avg / 1% Low) modes.
 */
public final class ButterFpsHud {
	private static volatile boolean loggedRenderError = false;
	private static int cachedFps = Integer.MIN_VALUE;
	private static int cachedAvgFps = Integer.MIN_VALUE;
	private static int cachedOnePercentLow = Integer.MIN_VALUE;
	private static FpsHudMode cachedMode = null;
	private static String cachedLanguage = null;
	private static Component cachedText = null;
	private static int cachedTextW = 0;

	private ButterFpsHud() {
	}

	public static void render(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
		try {
			Minecraft mc = Minecraft.getInstance();
			if (mc == null || mc.level == null || mc.options == null
				|| mc.gui == null || mc.gui.hud == null || mc.gui.hud.isHidden()) {
				return;
			}
			ButterConfig config = ButterConfigManager.get();
			FpsHudMode mode = config.general.fpsHudMode;
			if (mode == null || mode == FpsHudMode.OFF) {
				return;
			}

			ButterMetrics metrics = ButterMetrics.getInstance();
			int fps = mc.getFps();
			if (fps <= 0) {
				fps = metrics.getCurrentFps();
			}

			int avgFps = 0;
			int onePercentLow = 0;
			if (mode == FpsHudMode.DETAILED) {
				avgFps = metrics.getRollingAverageFps();
				onePercentLow = metrics.getRollingOnePercentLowFps();
				if (avgFps <= 0) {
					avgFps = fps;
				}
				if (onePercentLow <= 0) {
					onePercentLow = fps;
				}
			}

			String language = mc.getLanguageManager() != null ? mc.getLanguageManager().getSelected() : "";
			if (cachedText == null
				|| mode != cachedMode
				|| fps != cachedFps
				|| (mode == FpsHudMode.DETAILED && (avgFps != cachedAvgFps || onePercentLow != cachedOnePercentLow))
				|| !java.util.Objects.equals(language, cachedLanguage)) {
				cachedMode = mode;
				cachedFps = fps;
				cachedAvgFps = avgFps;
				cachedOnePercentLow = onePercentLow;
				cachedLanguage = language;
				if (mode == FpsHudMode.DETAILED) {
					cachedText = Component.translatable(
						"butter.fps_hud.detailed",
						Integer.toString(fps),
						Integer.toString(avgFps),
						Integer.toString(onePercentLow)
					);
				} else {
					cachedText = Component.translatable("butter.fps_hud.simple", Integer.toString(fps));
				}
				cachedTextW = mc.font.width(cachedText);
			}

			Component text = cachedText;

			int textColor;
			if (fps >= 60) {
				textColor = 0xFF55FF55;
			} else if (fps >= 30) {
				textColor = 0xFFFFDD55;
			} else {
				textColor = 0xFFFF5555;
			}

			int screenW = mc.getWindow().getGuiScaledWidth();
			int screenH = mc.getWindow().getGuiScaledHeight();
			int textW = cachedTextW;
			int boxW = textW + 10;
			int boxH = mc.font.lineHeight + 6;
			int margin = 6;

			FpsHudPosition position = config.general.fpsHudPosition != null
				? config.general.fpsHudPosition
				: FpsHudPosition.TOP_LEFT;

			int boxX = switch (position) {
				case TOP_LEFT, BOTTOM_LEFT -> margin;
				case TOP_RIGHT, BOTTOM_RIGHT -> Math.max(margin, screenW - boxW - margin);
			};
			int boxY = switch (position) {
				case TOP_LEFT, TOP_RIGHT -> margin;
				case BOTTOM_LEFT, BOTTOM_RIGHT -> Math.max(margin, screenH - boxH - margin);
			};

			graphics.fill(boxX, boxY, boxX + boxW, boxY + boxH, 0xAA101016);
			graphics.outline(boxX, boxY, boxW, boxH, 0xFF3E3E52);
			graphics.text(mc.font, text, boxX + 5, boxY + 3, textColor);
		} catch (Throwable t) {
			if (!loggedRenderError) {
				loggedRenderError = true;
				ButterClientMod.LOGGER.warn("[Butter] FPS HUD render error; skipping overlay.", t);
			}
		}
	}
}
