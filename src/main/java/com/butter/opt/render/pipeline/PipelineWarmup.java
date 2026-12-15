package com.butter.opt.render.pipeline;

import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.metrics.ButterMetrics;
import com.butter.mixin.render.PipelineCacheAccessor;
import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.util.Util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Compiles, ahead of time and off the render thread, the render pipelines that were compiled on
 * first use in earlier sessions.
 *
 * <p>On a resource reload the game compiles every pipeline registered in {@link RenderPipelines}
 * in the background. Pipelines that mods build themselves are not in that list: the first time one
 * is drawn, {@link PipelineCache#get} compiles it and the render thread waits for it, so the frame
 * stalls, every session. Here those first-use compiles are timed and their names kept in
 * {@code config/butter-cache/pipeline-warmup.txt}. In later sessions, as soon as a pipeline with one
 * of those names is built and the game's pipeline cache exists, it is compiled on a background
 * thread and put in the cache on the render thread when done, before the game asks for it. If the
 * game asks first, it waits for that compile instead of starting another.
 *
 * <p>Polydium (LazyPipelines) re-adds such pipelines to the compile list on a resource reload in
 * the same session; this adds the sessions after it. Nothing here changes how a pipeline is
 * compiled, only when.
 */
public final class PipelineWarmup {
	private static final int MAX_NAMES = 1024;
	private static final int MAX_INSERTS_PER_FRAME = 8;
	private static final long SAVE_DELAY_NANOS = 5_000_000_000L;

	private static final Object LOCK = new Object();
	private static final Map<String, RenderPipeline> built = new java.util.HashMap<>();
	private static final Map<RenderPipeline, Pending> pending = new IdentityHashMap<>();
	private static Set<String> wanted;
	private static Set<RenderPipeline> registered;
	private static boolean dirty;
	private static long dirtySince;
	private static PipelineCache scheduledFor;
	private static final Set<String> scheduledNames = new java.util.HashSet<>();

	private static long stalls;
	private static long stallNanos;
	private static long maxStallNanos;
	private static long warmed;
	private static long warmJoins;
	private static long benchStalls;
	private static long benchStallNanos;
	private static long benchMaxStallNanos;

	private record Pending(PipelineCache cache, CompletableFuture<CompiledRenderPipeline.Pending> future) {
	}

	private PipelineWarmup() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.pacing.pipelineWarmup;
	}

	private static Path file() {
		return FabricLoader.getInstance().getGameDir().resolve("config").resolve("butter-cache").resolve("pipeline-warmup.txt");
	}

	private static Set<String> wanted() {
		if (wanted == null) {
			wanted = new LinkedHashSet<>();
			try {
				Path path = file();
				if (Files.isRegularFile(path)) {
					for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
						String name = line.trim();
						if (!name.isEmpty() && wanted.size() < MAX_NAMES) {
							wanted.add(name);
						}
					}
				}
			} catch (IOException | RuntimeException e) {
				ButterClientMod.LOGGER.warn("[Butter] Could not read the pipeline warmup list.", e);
			}
		}
		return wanted;
	}

	/** Every pipeline built through {@link RenderPipeline.Builder#build()}. */
	public static void onBuilt(RenderPipeline pipeline) {
		if (pipeline == null || pipeline.getLocation() == null) {
			return;
		}
		synchronized (LOCK) {
			String name = pipeline.getLocation().toString();
			if (!wanted().contains(name)) {
				return;
			}
			built.put(name, pipeline);
			if (RenderSystem.isOnRenderThread()) {
				PipelineCache cache = currentCache();
				if (cache != null && cache == scheduledFor && isEnabled()) {
					schedule(cache, pipeline);
				}
			}
		}
	}

	/** The game switched to a new pipeline cache (after a resource reload). */
	public static void onCacheChanged() {
		synchronized (LOCK) {
			scheduledFor = null;
		}
	}

	private static PipelineCache currentCache() {
		return com.butter.mixin.render.RenderSystemPipelineCacheAccessor.butter$currentPipelineCache();
	}

	private static void schedule(PipelineCache cache, RenderPipeline pipeline) {
		if (!scheduledNames.add(pipeline.getLocation().toString())) {
			return;
		}
		if (pending.containsKey(pipeline) || ((PipelineCacheAccessor) cache).butter$cache().containsKey(pipeline)) {
			return;
		}
		try {
			PipelineCacheAccessor access = (PipelineCacheAccessor) cache;
			CompletableFuture<CompiledRenderPipeline.Pending> future =
				access.butter$device().compilePipeline(pipeline, access.butter$shaderSource(), Util.backgroundExecutor());
			pending.put(pipeline, new Pending(cache, future));
		} catch (RuntimeException e) {
			ButterClientMod.LOGGER.debug("[Butter] Pipeline warmup could not start for {}.", pipeline.getLocation(), e);
		}
	}

	/** Render thread, once per frame: start compiles for a new cache, and file finished ones. */
	public static void onFrame() {
		synchronized (LOCK) {
			PipelineCache cache = currentCache();
			if (cache != null && isEnabled() && scheduledFor != cache) {
				scheduledFor = cache;
				scheduledNames.clear();
				for (String name : wanted()) {
					RenderPipeline pipeline = built.get(name);
					if (pipeline != null) {
						schedule(cache, pipeline);
					}
				}
			}
			if (!pending.isEmpty()) {
				// Take the finished compiles out first: an IdentityHashMap entry is dead once removed, and
				// inserting into the cache can call back into onMiss, which also removes from the map.
				List<RenderPipeline> done = new ArrayList<>();
				List<Pending> donePending = new ArrayList<>();
				for (var it = pending.entrySet().iterator(); it.hasNext() && done.size() < MAX_INSERTS_PER_FRAME; ) {
					var entry = it.next();
					if (entry.getValue().future().isDone()) {
						done.add(entry.getKey());
						donePending.add(entry.getValue());
					}
				}
				for (RenderPipeline pipeline : done) {
					pending.remove(pipeline);
				}
				int inserted = 0;
				for (int i = 0; i < done.size(); i++) {
					RenderPipeline key = done.get(i);
					Pending p = donePending.get(i);
					if (p.cache() != cache || p.future().isCompletedExceptionally()) {
						continue;
					}
					Map<RenderPipeline, CompiledRenderPipeline> map = ((PipelineCacheAccessor) cache).butter$cache();
					if (map.containsKey(key)) {
						continue;
					}
					try {
						CompiledRenderPipeline compiled = p.future().join().finishCompile();
						if (compiled != null) {
							cache.insert(key, compiled);
							warmed++;
							inserted++;
						}
					} catch (RuntimeException e) {
						ButterClientMod.LOGGER.debug("[Butter] Pipeline warmup failed for {}.", key.getLocation(), e);
					}
				}
			}
			if (dirty && System.nanoTime() - dirtySince > SAVE_DELAY_NANOS) {
				dirty = false;
				List<String> lines = new ArrayList<>(wanted());
				Util.ioPool().execute(() -> save(lines));
			}
		}
	}

	private static void save(List<String> lines) {
		try {
			Path path = file();
			Files.createDirectories(path.getParent());
			Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
			Files.write(tmp, lines, StandardCharsets.UTF_8);
			Files.move(tmp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException | RuntimeException e) {
			ButterClientMod.LOGGER.warn("[Butter] Could not save the pipeline warmup list.", e);
		}
	}

	/**
	 * A cache miss in {@link PipelineCache#get}: hands back the warmup compile when one is running
	 * for this pipeline and cache, else starts the game's own compile.
	 */
	public static CompletableFuture<CompiledRenderPipeline.Pending> onMiss(PipelineCache cache, RenderPipeline pipeline,
		java.util.function.Supplier<CompletableFuture<CompiledRenderPipeline.Pending>> compile) {
		synchronized (LOCK) {
			Pending p = pending.get(pipeline);
			if (p != null && p.cache() == cache) {
				pending.remove(pipeline);
				warmJoins++;
				return p.future();
			}
		}
		return compile.get();
	}

	/** Time the render thread waited for a first-use compile; remembers the pipeline's name. */
	public static void onStall(RenderPipeline pipeline, long nanos) {
		stalls++;
		stallNanos += nanos;
		maxStallNanos = Math.max(maxStallNanos, nanos);
		if (ButterMetrics.getInstance().isSubsystemTimingActive()) {
			benchStalls++;
			benchStallNanos += nanos;
			benchMaxStallNanos = Math.max(benchMaxStallNanos, nanos);
		}
		if (pipeline == null || pipeline.getLocation() == null || !isEnabled() || isRegistered(pipeline)) {
			return;
		}
		synchronized (LOCK) {
			Set<String> names = wanted();
			if (names.size() < MAX_NAMES && names.add(pipeline.getLocation().toString())) {
				if (!dirty) {
					dirty = true;
					dirtySince = System.nanoTime();
				}
			}
		}
	}

	private static boolean isRegistered(RenderPipeline pipeline) {
		if (registered == null) {
			Set<RenderPipeline> set = Collections.newSetFromMap(new IdentityHashMap<>());
			set.addAll(RenderPipelines.requiredPipelines());
			set.addAll(RenderPipelines.optionalPipelines());
			registered = set;
		}
		return registered.contains(pipeline);
	}

	public static long[] beginBench() {
		benchStalls = 0L;
		benchStallNanos = 0L;
		benchMaxStallNanos = 0L;
		return new long[] {warmed, warmJoins};
	}

	public static String statsText(long[] start) {
		String warm = isEnabled()
			? String.format(Locale.ROOT, " | pré-compilados: %d nesta medição (%d no total, lista com %d), %d pedidos antes de terminar",
				warmed - start[0], warmed, wanted().size(), warmJoins - start[1])
			: " | pré-compilação desligada";
		return String.format(Locale.ROOT,
			"Pipelines no primeiro uso -> %d esperas, %.1f ms no total, pior %.1f ms (sessão: %d, pior %.1f ms)%s%n",
			benchStalls, benchStallNanos / 1e6, benchMaxStallNanos / 1e6, stalls, maxStallNanos / 1e6, warm);
	}
}
