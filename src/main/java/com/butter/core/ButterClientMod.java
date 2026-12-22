package com.butter.core;

import com.butter.config.ButterConfigManager;
import com.butter.learning.WorldPatternLearner;
import com.butter.metrics.ButterMetrics;
import com.butter.opt.chunk.BelowFeetSelectiveMesher;
import com.butter.opt.modpack.ModCompatDetector;
import com.butter.opt.modpack.SectionRebuildDebouncer;
import com.butter.opt.quality.SmartTextureAnimationController;
import com.butter.opt.quality.SmoothZoomController;
import com.butter.ui.ButterConfigScreen;
import com.butter.ui.ButterFpsHud;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Client-side entrypoint for the Butter optimization mod.
 */
public class ButterClientMod implements ClientModInitializer {
	public static final String MOD_ID = "butter";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private static final AtomicBoolean PENDING_OPEN_UI = new AtomicBoolean(false);

	public static void requestOpenConfigScreen() {
		PENDING_OPEN_UI.set(true);
	}

	@Override
	public void onInitializeClient() {
		ButterConfigManager.load();
		if (ButterConfigManager.get().general.modEnabled && ButterConfigManager.get().general.limitLogSpam) {
			com.butter.opt.log.LogSpamLimiter.install();
		}
		com.butter.config.SettingsRegressionGuard.install();
		com.butter.opt.chunk.LeafFaceCulling.install();
		com.butter.opt.chunk.lod.SectionLod.install();
		ButterCommands.register();
		SmoothZoomController.getInstance().registerKeyBinding();
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(MOD_ID, "fps_hud"), ButterFpsHud::render);

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			if (PENDING_OPEN_UI.compareAndSet(true, false)) {
				client.gui.setScreen(new ButterConfigScreen(null));
			}
			ButterMetrics.getInstance().tickBenchmarkCheck();
			BelowFeetSelectiveMesher.getInstance().onClientTick(client);
			SectionRebuildDebouncer.getInstance().onClientTick(client);
			SmartTextureAnimationController.getInstance().onClientTick(client);
			com.butter.opt.chunk.cache.SectionMeshCache.getInstance().update(client);
			WorldPatternLearner.getInstance().onClientTick(client);
			com.butter.config.SettingsRegressionGuard.getInstance().onClientTick(client);
		});

		net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STOPPING.register(client ->
			com.butter.opt.chunk.cache.SectionMeshCache.getInstance().onClientStopping());

		ModCompatDetector compat = ModCompatDetector.getInstance();
		if (compat.hasDetectedMods()) {
			LOGGER.info(
				"[Butter] Detected performance mods: {} (avoidDuplicateModWork={}).",
				compat.getDetectedSummary(),
				ButterConfigManager.get().general.avoidDuplicateModWork
			);
		}
		LOGGER.info("Butter client initialized (profile: {}).",
			ButterConfigManager.get().general.profile.getDisplayName());
	}
}
