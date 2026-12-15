package com.butter.tuning;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.config.ButterProfile;
import com.butter.core.ButterClientMod;
import com.butter.metrics.ButterBenchmark;
import com.butter.metrics.ButterMetrics;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Settings and benchmark plumbing for {@link ButterAutoTuner}: applies a settings patch, measures a
 * benchmark from a worker thread and puts settings back. Game state is touched on the render thread.
 */
public final class TuningSupport {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	private static final long RENDER_CALL_TIMEOUT_S = 10;
	private static final int BENCH_TIMEOUT_S = 60;
	/** Settings a tuning patch must not change. */
	private static final List<String> PROTECTED = List.of("general.profile");

	private TuningSupport() {
	}

	static String butterVersion() {
		try {
			return FabricLoader.getInstance().getModContainer(ButterClientMod.MOD_ID)
				.map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("?");
		} catch (Throwable t) {
			return "?";
		}
	}


	static ButterBenchmark.BenchmarkReport runBenchmark(int settleSeconds, StringBuilder notes) throws Exception {
		return runBenchmark(settleSeconds, notes, false, null);
	}

	/**
	 * Runs one benchmark from a worker thread, blocking until it ends.
	 * @param cancelled checked while waiting; when it turns true the wait ends with an exception (the run itself finishes on its own)
	 */
	static ButterBenchmark.BenchmarkReport runBenchmark(int settleSeconds, StringBuilder notes, boolean quiet,
			java.util.function.BooleanSupplier cancelled) throws Exception {
		int settle = Math.max(0, Math.min(60, settleSeconds));
		Minecraft mc = Minecraft.getInstance();
		Boolean previousPauseOnLostFocus = onRender(() -> {
			if (mc.level == null || mc.player == null) {
				throw new IllegalStateException("No world is loaded: ask the user to join a world first.");
			}
			if (ButterMetrics.getInstance().isBenchmarkRunning()) {
				throw new IllegalStateException("A benchmark is already running; try again in a few seconds.");
			}
			boolean prev = mc.options.pauseOnLostFocus;
			mc.options.pauseOnLostFocus = false; // the user is likely looking at the assistant, not the game
			Screen screen = mc.gui.screen();
			if (screen instanceof PauseScreen) {
				mc.gui.setScreen(null);
				notes.append("Note: closed the pause menu for the run.\n");
			} else if (screen != null) {
				notes.append("Warning: a screen is open (").append(screen.getClass().getSimpleName())
					.append("), which affects the numbers.\n");
			}
			mc.getFramerateLimitTracker().onInputReceived();
			return prev;
		});
		try {
			if (settle > 0) {
				waitKeepingAwake(settle * 1000L, cancelled);
			}
			CompletableFuture<ButterBenchmark.BenchmarkReport> done = new CompletableFuture<>();
			Boolean started = onRender(() -> {
				mc.getFramerateLimitTracker().onInputReceived();
				return ButterMetrics.getInstance().startBenchmark(done::complete, quiet);
			});
			if (!Boolean.TRUE.equals(started)) {
				throw new IllegalStateException("A benchmark is already running; try again in a few seconds.");
			}
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(BENCH_TIMEOUT_S);
			while (true) {
				try {
					return done.get(2, TimeUnit.SECONDS);
				} catch (TimeoutException stillRunning) {
					if (cancelled != null && cancelled.getAsBoolean()) {
						throw new java.util.concurrent.CancellationException("cancelled");
					}
					if (System.nanoTime() > deadline) {
						throw new IllegalStateException("The benchmark did not finish in " + BENCH_TIMEOUT_S + " s (is the game frozen or minimized?).");
					}
					// keep the "AFK" frame rate limiter from capping the run
					mc.execute(() -> mc.getFramerateLimitTracker().onInputReceived());
				}
			}
		} finally {
			boolean prev = previousPauseOnLostFocus;
			mc.execute(() -> mc.options.pauseOnLostFocus = prev);
		}
	}

	private static void waitKeepingAwake(long millis, java.util.function.BooleanSupplier cancelled) throws InterruptedException {
		Minecraft mc = Minecraft.getInstance();
		long end = System.currentTimeMillis() + millis;
		while (true) {
			long left = end - System.currentTimeMillis();
			if (left <= 0) {
				return;
			}
			if (cancelled != null && cancelled.getAsBoolean()) {
				throw new java.util.concurrent.CancellationException("cancelled");
			}
			mc.execute(() -> mc.getFramerateLimitTracker().onInputReceived());
			Thread.sleep(Math.min(left, 2000));
		}
	}

	static String summary(ButterBenchmark.BenchmarkReport r) {
		String s = String.format(Locale.ROOT, "%.1f FPS avg, 1%% low %.1f, 0.1%% low %.1f, frame time avg %.2f / p95 %.2f / p99 %.2f ms, worst %.1f ms (%d frames)",
			r.averageFps(), r.onePercentLowFps(), r.zeroPointOnePercentLowFps(), r.averageFrameTimeMs(),
			r.p95FrameTimeMs(), r.p99FrameTimeMs(), r.worstFrameTimeMs(), r.totalFrames());
		if (r.phases() != null) {
			s += "; spikes mostly in " + r.phases().dominantSpikePhase();
		}
		return s;
	}

	static double rel(double now, double base) {
		return base <= 0 ? 0 : (now - base) / base;
	}

	// ---------------------------------------------------------------- settings plumbing

	/** Checks sections, keys and value types without changing anything. */
	private static void validatePatch(JsonObject patch) {
		buildPatched(ButterConfigManager.get(), patch);
	}

	private static ButterConfig buildPatched(ButterConfig base, JsonObject patch) {
		if (patch.isEmpty()) {
			throw new IllegalArgumentException("settings is empty. Example: {\"visibility\": {\"surfaceCaveCulling\": false}}");
		}
		JsonObject tree = GSON.toJsonTree(base).getAsJsonObject();
		List<String> problems = new ArrayList<>();
		for (Map.Entry<String, JsonElement> sec : patch.entrySet()) {
			JsonElement target = tree.get(sec.getKey());
			if (target == null || !target.isJsonObject()) {
				problems.add("unknown section \"" + sec.getKey() + "\" (sections: " + String.join(", ", tree.keySet()) + ")");
				continue;
			}
			if (!sec.getValue().isJsonObject()) {
				problems.add("\"" + sec.getKey() + "\" must be an object of key -> value");
				continue;
			}
			JsonObject t = target.getAsJsonObject();
			for (Map.Entry<String, JsonElement> kv : sec.getValue().getAsJsonObject().entrySet()) {
				String path = sec.getKey() + "." + kv.getKey();
				JsonElement old = t.get(kv.getKey());
				if (old == null) {
					problems.add("unknown key " + path + " (keys: " + String.join(", ", t.keySet()) + ")");
				} else if (PROTECTED.contains(path)) {
					problems.add(path + " can only be changed in the game"
						+ (path.equals("general.profile") ? " (use butter_apply_profile)" : ""));
				} else if (!sameKind(old, kv.getValue())) {
					problems.add(path + " expects " + kind(old) + ", got " + kv.getValue());
				} else {
					t.add(kv.getKey(), kv.getValue());
				}
			}
		}
		if (!problems.isEmpty()) {
			throw new IllegalArgumentException("Nothing was changed: " + String.join("; ", problems) + ".");
		}
		ButterConfig next = GSON.fromJson(tree, ButterConfig.class);
		next.sanitize();
		next.general.profile = ButterProfile.CUSTOM;
		return next;
	}

	/** Applies a patch on the render thread and returns path -> {old, new} for what actually changed. */
	static Map<String, String[]> applyPatch(JsonObject patch) throws Exception {
		ButterConfig before = ButterConfigManager.get().copy();
		ButterConfig next = buildPatched(before, patch);
		Map<String, String[]> changes = diff(before, next, patch);
		if (changes.isEmpty()) {
			return changes;
		}
		onRender(() -> {
			ButterConfigManager.applyAndSave(next);
			return null;
		});
		return changes;
	}

	static void revertTo(ButterConfig config) throws Exception {
		onRender(() -> {
			ButterConfigManager.applyAndSave(config);
			return null;
		});
	}

	/** path -> {old, new}; with {@code only}, limited to the keys it names. */
	private static Map<String, String[]> diff(ButterConfig a, ButterConfig b, JsonObject only) {
		JsonObject ta = GSON.toJsonTree(a).getAsJsonObject();
		JsonObject tb = GSON.toJsonTree(b).getAsJsonObject();
		Map<String, String[]> out = new LinkedHashMap<>();
		for (String sec : tb.keySet()) {
			if (!tb.get(sec).isJsonObject() || !ta.has(sec)) {
				continue;
			}
			JsonObject sa = ta.getAsJsonObject(sec);
			JsonObject sb = tb.getAsJsonObject(sec);
			for (String key : sb.keySet()) {
				if (only != null && !(only.has(sec) && only.get(sec).isJsonObject() && only.getAsJsonObject(sec).has(key))) {
					continue;
				}
				JsonElement va = sa.get(key);
				JsonElement vb = sb.get(key);
				if (va == null || !va.equals(vb)) {
					out.put(sec + "." + key, new String[] {String.valueOf(va), String.valueOf(vb)});
				}
			}
		}
		return out;
	}

	static String describe(Map<String, String[]> changes) {
		StringBuilder sb = new StringBuilder();
		changes.forEach((k, v) -> sb.append("  ").append(k).append(": ").append(v[0]).append(" -> ").append(v[1]).append('\n'));
		return sb.toString();
	}

	private static boolean sameKind(JsonElement old, JsonElement value) {
		if (!old.isJsonPrimitive() || !value.isJsonPrimitive()) {
			return false;
		}
		JsonPrimitive o = old.getAsJsonPrimitive();
		JsonPrimitive v = value.getAsJsonPrimitive();
		return (o.isBoolean() && v.isBoolean()) || (o.isNumber() && v.isNumber()) || (o.isString() && v.isString());
	}

	private static String kind(JsonElement e) {
		if (e.isJsonPrimitive()) {
			JsonPrimitive p = e.getAsJsonPrimitive();
			return p.isBoolean() ? "true/false" : p.isNumber() ? "a number" : "a string";
		}
		return "an object";
	}

	// ---------------------------------------------------------------- helpers

	static <T> T onRender(Supplier<T> task) throws Exception {
		Minecraft mc = Minecraft.getInstance();
		if (mc.isSameThread()) {
			return task.get();
		}
		try {
			return mc.submit(task).get(RENDER_CALL_TIMEOUT_S, TimeUnit.SECONDS);
		} catch (java.util.concurrent.ExecutionException e) {
			Throwable cause = e.getCause();
			if (cause instanceof RuntimeException re) {
				throw re;
			}
			throw e;
		} catch (TimeoutException e) {
			throw new IllegalStateException("The game did not respond within " + RENDER_CALL_TIMEOUT_S + " s (loading or frozen?).");
		}
	}

	private static double round(double v) {
		return Math.round(v * 100.0) / 100.0;
	}
}
