package com.butter.config;

import com.butter.tuning.ButterAutoTuner;
import com.butter.core.ButterClientMod;
import com.butter.metrics.ButterMetrics;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.Locale;
import java.util.Map;

/**
 * Automatic rollback of Butter setting changes that make the game run worse.
 *
 * <p>Every second of normal play (in a world, no screen open, not paused, window focused) the
 * average frame time and the 1% low are sampled. When performance settings change (from the
 * config screen, a command or the MCP bridge), the samples from just before the change are the
 * baseline; after a settle time the same is measured again. If the average frame time got clearly
 * worse <em>and</em> the 1% low dropped too, the previous settings are restored and the player is
 * told in chat. Both thresholds sit above the normal scene-to-scene noise (about 10%). Changes to
 * display-only settings (the {@code general} section: HUD, bridge, telemetry) aren't watched, and
 * nothing is watched while a benchmark or the auto-tuner is running.
 */
public final class SettingsRegressionGuard {
	private static final SettingsRegressionGuard INSTANCE = new SettingsRegressionGuard();
	private static final Gson GSON = new Gson();

	private static final int HISTORY = 12;
	private static final int BASELINE_SAMPLES = 8;
	private static final int SETTLE_SECONDS = 8;
	private static final int MEASURE_SECONDS = 10;
	/** Average frame time must grow by more than this… */
	private static final double MAX_FRAMETIME_GROWTH = 0.20;
	/** …and the 1% low fall by more than this, for a rollback. */
	private static final double MAX_LOW_DROP = 0.15;

	private final double[] frameMs = new double[HISTORY];
	private final double[] lowFps = new double[HISTORY];
	private int historyCount;
	private int historyHead;
	private int tickCounter;

	private ButterConfig accepted;
	private ButterConfig previous;
	private double baselineMs;
	private double baselineLow;
	private int settleLeft;
	private int measured;
	private double measuredMsSum;
	private double measuredLowSum;
	private boolean watching;
	private boolean applyingRollback;

	private SettingsRegressionGuard() {
	}

	public static SettingsRegressionGuard getInstance() {
		return INSTANCE;
	}

	public static void install() {
		INSTANCE.accepted = ButterConfigManager.get().copy();
		ButterConfigManager.addListener(INSTANCE::onConfigChanged);
	}

	private synchronized void onConfigChanged(ButterConfig next) {
		if (next == null) {
			return;
		}
		if (applyingRollback || accepted == null) {
			accepted = next.copy();
			return;
		}
		boolean busy = ButterMetrics.getInstance().isBenchmarkRunning() || ButterAutoTuner.getInstance().isRunning();
		if (!next.general.autoRollbackOnRegression || busy || !changesPerformance(accepted, next)) {
			accepted = next.copy();
			stopWatching();
			return;
		}
		if (historyCount < BASELINE_SAMPLES) {
			// Not enough play measured before the change to judge it.
			accepted = next.copy();
			stopWatching();
			return;
		}
		// A change during a watch keeps the original "before" settings and baseline.
		if (!watching) {
			previous = accepted;
			baselineMs = recentAverage(frameMs, BASELINE_SAMPLES);
			baselineLow = recentAverage(lowFps, BASELINE_SAMPLES);
		}
		accepted = next.copy();
		watching = true;
		settleLeft = SETTLE_SECONDS;
		measured = 0;
		measuredMsSum = 0.0;
		measuredLowSum = 0.0;
	}

	/** Client tick (20/s). */
	public void onClientTick(Minecraft mc) {
		if (++tickCounter < 20) {
			return;
		}
		tickCounter = 0;
		try {
			boolean playing = mc != null && mc.level != null && mc.player != null && mc.gui != null
				&& mc.gui.screen() == null && !mc.isPaused() && mc.isWindowActive();
			ButterMetrics metrics = ButterMetrics.getInstance();
			if (!playing || metrics.isBenchmarkRunning() || ButterAutoTuner.getInstance().isRunning()) {
				return;
			}
			double ms = metrics.getAverageFrameTimeMs();
			double low = metrics.getRollingOnePercentLowFps();
			if (!(ms > 0.0) || !(low > 0.0)) {
				return;
			}
			synchronized (this) {
				if (!watching) {
					frameMs[historyHead] = ms;
					lowFps[historyHead] = low;
					historyHead = (historyHead + 1) % HISTORY;
					historyCount = Math.min(HISTORY, historyCount + 1);
					return;
				}
				if (settleLeft > 0) {
					settleLeft--;
					return;
				}
				measuredMsSum += ms;
				measuredLowSum += low;
				if (++measured < MEASURE_SECONDS) {
					return;
				}
				judge(mc, measuredMsSum / measured, measuredLowSum / measured);
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.debug("[Butter] Settings regression check skipped.", t);
		}
	}

	private void judge(Minecraft mc, double afterMs, double afterLow) {
		double growth = baselineMs > 0.0 ? afterMs / baselineMs - 1.0 : 0.0;
		double lowDrop = baselineLow > 0.0 ? 1.0 - afterLow / baselineLow : 0.0;
		ButterConfig before = previous;
		stopWatching();
		historyCount = 0;
		if (growth > MAX_FRAMETIME_GROWTH && lowDrop > MAX_LOW_DROP && before != null) {
			ButterClientMod.LOGGER.info(
				"[Butter] Setting change made frames slower ({} -> {} ms, 1% low {} -> {} FPS); restoring the previous settings.",
				fmt(baselineMs), fmt(afterMs), fmt(baselineLow), fmt(afterLow));
			ButterConfig restored = before.copy();
			restored.general = ButterConfigManager.get().general.copy();
			applyingRollback = true;
			try {
				ButterConfigManager.applyAndSave(restored);
			} finally {
				applyingRollback = false;
			}
			if (mc.player != null) {
				mc.player.sendSystemMessage(Component.translatable("butter.rollback.reverted",
					fmt(1000.0 / baselineMs), fmt(1000.0 / afterMs)).withStyle(ChatFormatting.YELLOW));
			}
		}
	}

	private void stopWatching() {
		watching = false;
		previous = null;
		settleLeft = 0;
		measured = 0;
	}

	public synchronized boolean isWatching() {
		return watching;
	}

	/** Whether anything outside the {@code general} section differs. */
	private static boolean changesPerformance(ButterConfig a, ButterConfig b) {
		JsonObject ta = GSON.toJsonTree(a).getAsJsonObject();
		JsonObject tb = GSON.toJsonTree(b).getAsJsonObject();
		for (Map.Entry<String, JsonElement> e : tb.entrySet()) {
			if (e.getKey().equals("general")) {
				continue;
			}
			if (!e.getValue().equals(ta.get(e.getKey()))) {
				return true;
			}
		}
		return false;
	}

	private double recentAverage(double[] ring, int n) {
		int count = Math.min(n, historyCount);
		double sum = 0.0;
		for (int i = 1; i <= count; i++) {
			sum += ring[(historyHead - i + HISTORY) % HISTORY];
		}
		return count > 0 ? sum / count : 0.0;
	}

	private static String fmt(double v) {
		return String.format(Locale.ROOT, "%.1f", v);
	}
}
