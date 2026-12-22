package com.butter.tuning;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.metrics.ButterBenchmark;
import com.google.gson.JsonObject;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.Function;

/**
 * {@code /butter autotune}: tunes Butter for the user's own machine and modpack with no AI needed.
 * Measures a baseline, then tries each candidate change one at a time with a benchmark, keeps it
 * only when the frame rate clearly improved and puts it back otherwise.
 *
 * <p>Runs on its own thread; game state is touched on the render thread through the bridge helpers.
 */
public final class ButterAutoTuner {
	private static final ButterAutoTuner INSTANCE = new ButterAutoTuner();
	/** Benchmarks of the same scene vary 3-5 %; a change has to beat that to be kept. */
	private static final double KEEP_SCORE = 0.03;
	/** ...and must not make either average FPS or 1 % lows clearly worse. */
	private static final double MAX_REGRESSION = -0.03;
	private static final int BASELINE_SETTLE_S = 10; // let the chat close and the scene settle first
	private static final int CANDIDATE_SETTLE_S = 6;
	private static final int BENCH_SECONDS = 15;

	private volatile boolean running;
	private volatile boolean cancelRequested;
	private volatile ButterConfig undoSnapshot;

	private ButterAutoTuner() {
	}

	public static ButterAutoTuner getInstance() {
		return INSTANCE;
	}

	public boolean isRunning() {
		return running;
	}

	/** @return false when a run is already in progress */
	public synchronized boolean start() {
		if (running) {
			return false;
		}
		running = true;
		cancelRequested = false;
		Thread t = new Thread(this::run, "Butter AutoTune");
		t.setDaemon(true);
		t.start();
		return true;
	}

	/** @return false when nothing is running */
	public boolean stop() {
		if (!running) {
			return false;
		}
		cancelRequested = true;
		return true;
	}

	/** Puts back the settings from before the last run. Render thread. */
	public boolean undo() {
		ButterConfig snapshot = undoSnapshot;
		if (snapshot == null || running) {
			return false;
		}
		ButterConfigManager.applyAndSave(snapshot);
		undoSnapshot = null;
		return true;
	}

	// ---------------------------------------------------------------- the run

	private void run() {
		ButterConfig pendingRevert = null;
		List<String> report = new ArrayList<>();
		try {
			ButterConfig original = ButterConfigManager.get().copy();
			undoSnapshot = original;
			List<Candidate> candidates = candidates();
			long applicable = candidates.stream().filter(c -> c.patch.apply(original) != null).count();
			if (applicable == 0) {
				say(Component.translatable("butter.cmd.autotune.nothing").withStyle(ChatFormatting.YELLOW));
				undoSnapshot = null;
				return;
			}
			int minutes = (int) Math.ceil(((BENCH_SECONDS + BASELINE_SETTLE_S) + (applicable + 2) * (BENCH_SECONDS + CANDIDATE_SETTLE_S + 1)) / 60.0);
			say(Component.translatable("butter.cmd.autotune.started", applicable, minutes).withStyle(ChatFormatting.YELLOW));
			report.add("Butter auto-tune " + TuningSupport.butterVersion() + " - " + LocalDateTime.now());

			ButterBenchmark.BenchmarkReport initial = bench(BASELINE_SETTLE_S);
			ButterBenchmark.BenchmarkReport baseline = initial;
			say(Component.translatable("butter.cmd.autotune.baseline", fmt(initial.averageFps()), fmt(initial.onePercentLowFps())));
			report.add("Baseline: " + TuningSupport.summary(initial));

			int index = 0;
			List<String> kept = new ArrayList<>();
			for (Candidate c : candidates) {
				checkCancelled();
				ButterConfig before = ButterConfigManager.get().copy();
				JsonObject patch = c.patch.apply(before);
				if (patch == null) {
					continue;
				}
				index++;
				if (index > applicable) {
					applicable = index; // an earlier change can make a later one apply
				}
				Component name = Component.translatable("butter.autotune.step." + c.id);
				say(Component.translatable("butter.cmd.autotune.testing", index, applicable, name).withStyle(ChatFormatting.GRAY));
				Map<String, String[]> changes = TuningSupport.applyPatch(patch);
				if (changes.isEmpty()) {
					continue;
				}
				pendingRevert = before;
				ButterBenchmark.BenchmarkReport b = bench(CANDIDATE_SETTLE_S);

				double fpsGain = TuningSupport.rel(b.averageFps(), baseline.averageFps());
				double lowGain = TuningSupport.rel(b.onePercentLowFps(), baseline.onePercentLowFps());
				double p99Gain = TuningSupport.rel(baseline.p99FrameTimeMs(), b.p99FrameTimeMs());
				double score = 0.4 * fpsGain + 0.4 * lowGain + 0.2 * p99Gain;
				boolean keep = score >= KEEP_SCORE && fpsGain >= MAX_REGRESSION && lowGain >= MAX_REGRESSION;
				String scoreText = String.format(Locale.ROOT, "%+.1f%%", score * 100);
				if (keep) {
					baseline = b;
					kept.add(c.id);
					say(Component.translatable("butter.cmd.autotune.kept", fmt(b.averageFps()), fmt(b.onePercentLowFps()), scoreText)
						.withStyle(ChatFormatting.GREEN));
				} else {
					TuningSupport.revertTo(before);
					say(Component.translatable("butter.cmd.autotune.reverted", fmt(b.averageFps()), fmt(b.onePercentLowFps()), scoreText)
						.withStyle(ChatFormatting.DARK_GRAY));
				}
				pendingRevert = null;
				report.add("");
				report.add((keep ? "KEPT     " : "REVERTED ") + c.id + String.format(Locale.ROOT,
					"  score %s (avg FPS %+.1f%%, 1%% low %+.1f%%, p99 %+.1f%%)", scoreText, fpsGain * 100, lowGain * 100, p99Gain * 100));
				report.add(TuningSupport.describe(changes).stripTrailing());
				report.add("  run: " + TuningSupport.summary(b));
			}

			if (kept.isEmpty()) {
				String file = writeReport(report, initial, baseline, kept);
				say(Component.translatable("butter.cmd.autotune.done",
					fmt(initial.averageFps()), fmt(baseline.averageFps()),
					fmt(initial.onePercentLowFps()), fmt(baseline.onePercentLowFps()),
					kept.size(), index, file).withStyle(ChatFormatting.GREEN));
				undoSnapshot = null;
				return;
			}

			// Confirmation: the first baseline can be off (the scene was still settling, a chunk was loading),
			// so measure the original and the final settings again, back to back.
			say(Component.translatable("butter.cmd.autotune.confirming").withStyle(ChatFormatting.GRAY));
			ButterConfig tuned = ButterConfigManager.get().copy();
			pendingRevert = tuned; // if stopped while the original settings are on, go back to the tuned ones
			TuningSupport.revertTo(original);
			ButterBenchmark.BenchmarkReport confirmBefore = bench(CANDIDATE_SETTLE_S);
			TuningSupport.revertTo(tuned);
			pendingRevert = null;
			ButterBenchmark.BenchmarkReport confirmAfter = bench(CANDIDATE_SETTLE_S);

			double fpsGain = TuningSupport.rel(confirmAfter.averageFps(), confirmBefore.averageFps());
			double lowGain = TuningSupport.rel(confirmAfter.onePercentLowFps(), confirmBefore.onePercentLowFps());
			double p99Gain = TuningSupport.rel(confirmBefore.p99FrameTimeMs(), confirmAfter.p99FrameTimeMs());
			double score = 0.4 * fpsGain + 0.4 * lowGain + 0.2 * p99Gain;
			boolean confirmed = score >= 0;
			report.add("");
			report.add(String.format(Locale.ROOT, "CONFIRMATION (original vs tuned, back to back): score %+.1f%% (avg FPS %+.1f%%, 1%% low %+.1f%%, p99 %+.1f%%) -> %s",
				score * 100, fpsGain * 100, lowGain * 100, p99Gain * 100, confirmed ? "kept" : "no gain, everything put back"));
			report.add("  original: " + TuningSupport.summary(confirmBefore));
			report.add("  tuned:    " + TuningSupport.summary(confirmAfter));
			if (!confirmed) {
				TuningSupport.revertTo(original);
				kept.clear();
			}
			String file = writeReport(report, confirmBefore, confirmed ? confirmAfter : confirmBefore, kept);
			if (confirmed) {
				say(Component.translatable("butter.cmd.autotune.done_confirmed",
					fmt(confirmBefore.averageFps()), fmt(confirmAfter.averageFps()),
					fmt(confirmBefore.onePercentLowFps()), fmt(confirmAfter.onePercentLowFps()),
					kept.size(), index, file).withStyle(ChatFormatting.GREEN));
			} else {
				undoSnapshot = null;
				say(Component.translatable("butter.cmd.autotune.not_confirmed",
					fmt(confirmBefore.averageFps()), fmt(confirmAfter.averageFps()),
					fmt(confirmBefore.onePercentLowFps()), fmt(confirmAfter.onePercentLowFps()), file).withStyle(ChatFormatting.YELLOW));
			}
		} catch (CancellationException e) {
			revertQuietly(pendingRevert);
			say(Component.translatable("butter.cmd.autotune.cancelled").withStyle(ChatFormatting.YELLOW));
		} catch (Throwable t) {
			revertQuietly(pendingRevert);
			ButterClientMod.LOGGER.warn("[Butter] Auto-tune failed.", t);
			say(Component.translatable("butter.cmd.autotune.failed", String.valueOf(t.getMessage())).withStyle(ChatFormatting.RED));
		} finally {
			running = false;
		}
	}

	private ButterBenchmark.BenchmarkReport bench(int settleSeconds) throws Exception {
		return TuningSupport.runBenchmark(settleSeconds, new StringBuilder(), true, () -> cancelRequested);
	}

	private void checkCancelled() {
		if (cancelRequested) {
			throw new CancellationException("cancelled");
		}
	}

	private static void revertQuietly(ButterConfig config) {
		if (config == null) {
			return;
		}
		try {
			TuningSupport.revertTo(config);
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Auto-tune could not put back a setting.", t);
		}
	}

	private static String writeReport(List<String> lines, ButterBenchmark.BenchmarkReport initial,
			ButterBenchmark.BenchmarkReport last, List<String> kept) {
		lines.add("");
		lines.add("Result: " + TuningSupport.summary(initial));
		lines.add("    ->  " + TuningSupport.summary(last));
		lines.add("Kept: " + (kept.isEmpty() ? "nothing" : String.join(", ", kept)));
		String name = "autotune-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now()) + ".txt";
		try {
			Path dir = FabricLoader.getInstance().getConfigDir().resolve("butter-benchmarks");
			Files.createDirectories(dir);
			Files.writeString(dir.resolve(name), String.join(System.lineSeparator(), lines) + System.lineSeparator(), StandardCharsets.UTF_8);
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Could not save the auto-tune report.", t);
		}
		ButterClientMod.LOGGER.info("[Butter] Auto-tune report:\n{}", String.join("\n", lines));
		return "config/butter-benchmarks/" + name;
	}

	private static void say(Component message) {
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> {
			if (mc.player != null) {
				mc.player.sendSystemMessage(message);
			}
		});
	}

	private static String fmt(double v) {
		return String.format(Locale.ROOT, "%.1f", v);
	}

	// ---------------------------------------------------------------- candidates

	private record Candidate(String id, Function<ButterConfig, JsonObject> patch) {
	}

	private static JsonObject patch(String section, String key, Object value) {
		JsonObject inner = new JsonObject();
		if (value instanceof Boolean b) {
			inner.addProperty(key, b);
		} else {
			inner.addProperty(key, (Number) value);
		}
		JsonObject outer = new JsonObject();
		outer.add(section, inner);
		return outer;
	}

	/**
	 * What to try, in order. Each returns the change to make from the current settings, or null when
	 * it does not apply (already on, already at the target, or its feature is off). Only changes that
	 * cost nothing or very little visually; the biggest expected wins first.
	 */
	private static List<Candidate> candidates() {
		List<Candidate> list = new ArrayList<>();
		list.add(new Candidate("occlusion_entity_culling", c -> c.modpackEntities.occlusionEntityCulling ? null
			: patch("modpackEntities", "occlusionEntityCulling", true)));
		list.add(new Candidate("wall_culling", c -> c.modpackEntities.wallCulling ? null
			: patch("modpackEntities", "wallCulling", true)));
		list.add(new Candidate("entity_tick_throttling", c -> c.modpackEntities.entityTickThrottling ? null
			: patch("modpackEntities", "entityTickThrottling", true)));
		list.add(new Candidate("surface_cave_culling", c -> c.visibility.surfaceCaveCulling ? null
			: patch("visibility", "surfaceCaveCulling", true)));
		list.add(new Candidate("directional_face_culling", c -> c.visibility.directionalFaceCulling ? null
			: patch("visibility", "directionalFaceCulling", true)));
		list.add(new Candidate("hud_throttle", c -> c.quality.hudThrottleHeavyElements ? null
			: patch("quality", "hudThrottleHeavyElements", true)));
		list.add(new Candidate("defer_cosmetic_particles", c -> c.pacing.deferCosmeticParticlesOverBudget ? null
			: patch("pacing", "deferCosmeticParticlesOverBudget", true)));
		list.add(new Candidate("entity_throttle_distance", c -> !c.modpackEntities.entityTickThrottling
			|| c.modpackEntities.entityThrottleDistance <= 16 ? null
			: patch("modpackEntities", "entityThrottleDistance", Math.max(16, c.modpackEntities.entityThrottleDistance - 8))));
		list.add(new Candidate("entity_throttle_interval", c -> !c.modpackEntities.entityTickThrottling
			|| c.modpackEntities.entityThrottleInterval >= 5 ? null
			: patch("modpackEntities", "entityThrottleInterval", c.modpackEntities.entityThrottleInterval + 1)));
		list.add(new Candidate("entity_cull_distance", c -> c.modpackEntities.entityCullDistance <= 56 ? null
			: patch("modpackEntities", "entityCullDistance", Math.max(56, c.modpackEntities.entityCullDistance - 16))));
		list.add(new Candidate("block_entity_distance", c -> !c.modpackEntities.blockEntityDistanceCulling
			|| c.modpackEntities.blockEntityRenderDistance <= 48 ? null
			: patch("modpackEntities", "blockEntityRenderDistance", Math.max(48, c.modpackEntities.blockEntityRenderDistance - 16))));
		list.add(new Candidate("hud_refresh_rate", c -> !c.quality.hudThrottleHeavyElements
			|| c.quality.hudHeavyElementRefreshHz <= 20 ? null
			: patch("quality", "hudHeavyElementRefreshHz", 20)));
		list.add(new Candidate("animated_texture_distance", c -> !c.quality.smartTextureAnimationCulling
			|| c.quality.animatedTextureDistance <= 32 ? null
			: patch("quality", "animatedTextureDistance", 32)));
		list.add(new Candidate("offscreen_animation_divisor", c -> !c.quality.smartTextureAnimationCulling
			|| c.quality.offscreenAnimationDivisor <= 0 || c.quality.offscreenAnimationDivisor >= 10 ? null
			: patch("quality", "offscreenAnimationDivisor", c.quality.offscreenAnimationDivisor + 2)));
		return list;
	}
}
