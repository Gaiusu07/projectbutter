package com.butter.opt.quality;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.opt.modpack.ModCompatDetector;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.world.level.material.FogType;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Applies granular OptiFine-style quality controls for terrain/underwater fog distance,
 * rain/snow precipitation density, clouds, and screen vignette.
 */
public final class VisualQualityController {
	private static final VisualQualityController INSTANCE = new VisualQualityController();

	private final AtomicBoolean fallbackTripped = new AtomicBoolean(false);

	private VisualQualityController() {
	}

	public static VisualQualityController getInstance() {
		return INSTANCE;
	}

	public void applyFogMultipliers(Camera camera, FogData fogData) {
		if (fallbackTripped.get() || camera == null || fogData == null) {
			return;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled) {
			return;
		}
		try {
			FogType fogType = camera.getFluidInCamera();
			double multiplier;
			if (fogType == FogType.WATER) {
				multiplier = config.quality.underwaterFogMultiplier;
			} else if (fogType == FogType.ATMOSPHERIC || fogType == FogType.NONE) {
				multiplier = config.quality.terrainFogMultiplier;
			} else {
				return;
			}

			if (Math.abs(multiplier - 1.0) <= 0.001) {
				return;
			}

			float scale = (float) Math.max(0.25, Math.min(3.0, multiplier));
			fogData.environmentalStart = Math.max(0.0f, fogData.environmentalStart * scale);
			fogData.environmentalEnd = Math.max(fogData.environmentalStart + 0.5f, fogData.environmentalEnd * scale);
			fogData.renderDistanceStart = Math.max(0.0f, fogData.renderDistanceStart * scale);
			fogData.renderDistanceEnd = Math.max(fogData.renderDistanceStart + 0.5f, fogData.renderDistanceEnd * scale);
			if (scale > 1.0f && (fogType == FogType.ATMOSPHERIC || fogType == FogType.NONE)) {
				fogData.skyEnd = Math.max(fogData.skyEnd, fogData.skyEnd * scale);
				fogData.cloudEnd = Math.max(fogData.cloudEnd, fogData.cloudEnd * scale);
			}
		} catch (Throwable t) {
			tripFallback("applyFogMultipliers", t);
		}
	}

	public void filterWeatherRenderState(WeatherRenderState state) {
		if (fallbackTripped.get() || state == null) {
			return;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled) {
			return;
		}
		try {
			double density = config.quality.weatherParticleDensity;
			if (density >= 0.99) {
				return;
			}
			if (density <= 0.01) {
				state.rainColumns.clear();
				state.snowColumns.clear();
				state.intensity = 0.0f;
				return;
			}
			thinColumns(state.rainColumns, density);
			thinColumns(state.snowColumns, density);
		} catch (Throwable t) {
			tripFallback("filterWeatherRenderState", t);
		}
	}

	public boolean shouldRenderClouds() {
		ButterConfig config = ButterConfigManager.get();
		return !config.general.modEnabled || config.quality.renderClouds;
	}

	public boolean shouldRenderVignette() {
		if (ModCompatDetector.getInstance().shouldYieldHudUiAndRedundantUploads()) {
			return true;
		}
		ButterConfig config = ButterConfigManager.get();
		return !config.general.modEnabled || config.quality.renderVignette;
	}

	public void tripFallback(String context, Throwable t) {
		if (fallbackTripped.compareAndSet(false, true)) {
			ButterClientMod.LOGGER.warn(
				"[Butter] VisualQualityController fallback activated in {} ({}).",
				context,
				t != null ? t.getClass().getSimpleName() : "unknown",
				t
			);
		}
	}

	private static void thinColumns(List<WeatherEffectRenderer.ColumnInstance> columns, double density) {
		if (columns.isEmpty()) {
			return;
		}
		int writeIdx = 0;
		double accumulator = 0.0;
		for (int i = 0; i < columns.size(); i++) {
			accumulator += density;
			if (accumulator >= 1.0) {
				accumulator -= 1.0;
				columns.set(writeIdx++, columns.get(i));
			}
		}
		if (writeIdx < columns.size()) {
			columns.subList(writeIdx, columns.size()).clear();
		}
	}
}
