package com.butter.metrics;

import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.opt.modpack.ModCompatDetector;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * 15-second deterministic client performance benchmark collector with p95/p99/0.1% low
 * percentiles, full Stage 1-6 diagnostics deltas, and async JSON/TXT report export.
 */
public final class ButterBenchmark {
	public static final long DURATION_NANOS = 15_000_000_000L;
	private static final DateTimeFormatter FILE_TIME_FMT =
		DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT);
	private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().create();

	private final long startTimeNanos;
	private final ButterDiagnostics.Snapshot startDiagnostics;
	private final long startTickCulled;
	private final long startRenderCulled;
	private final long startAnimateSkipped;
	private final long startFacingCulled;
	private final long startFacingDrawn;
	private final java.util.Map<net.minecraft.resources.Identifier, com.butter.opt.gui.HudElementCache.ElementStats> startHud = new java.util.HashMap<>();
	private final java.util.Map<String, EntityExtractProfiler.TypeStats> startEntities = new java.util.HashMap<>();
	private final java.util.Map<String, EntityExtractProfiler.TypeStats> startTicks = new java.util.HashMap<>();
	private final int startPrewarmed;
	private final TerrainGpuStats.Snapshot startGpu = TerrainGpuStats.getInstance().snapshot();
	private final com.butter.metrics.ModCostTracker.Snapshot startModCosts = com.butter.metrics.ModCostTracker.getInstance().snapshot();
	private final long startBePostFiltered = com.butter.opt.entities.BlockEntityCuller.getInstance().getPostFilteredDrops();
	private final long[] startGc = gcPauseTotals();
	private final com.butter.opt.translucency.AsyncTranslucencySorter.Stats startTranslucency = com.butter.opt.translucency.AsyncTranslucencySorter.getInstance().stats();
	private final com.butter.opt.chunk.mesh.FrapiFastLane.Snapshot startFrapi = com.butter.opt.chunk.mesh.FrapiFastLane.snapshot();
	private final long[] startCompact = com.butter.opt.chunk.vertex.CompactTerrainCodec.counters();
	private final long[] startGpuCull = com.butter.opt.visibility.gpu.GpuOcclusionCuller.getInstance().counters();
	private final long[] startHiZ = com.butter.opt.visibility.occlusion.HiZOcclusion.getInstance().counters();
	private final long[] startDirect = com.butter.opt.render.direct.DirectVertexWriter.counters();
	private final long[] startShadows = com.butter.opt.render.shadow.EntityShadows.counters();
	private final long[] startFog = com.butter.opt.visibility.FogSectionCulling.counters();
	private final boolean buildTrackerReset = resetBuildTracker();
	private final long[] startNet = com.butter.opt.pacing.PacketPacing.beginBench();
	private final long[] startDisplay = com.butter.opt.entities.display.DisplayEntityRetry.beginBench();
	private final long[] startPipelines = com.butter.opt.render.pipeline.PipelineWarmup.beginBench();
	private final long[] startVkState = com.butter.opt.render.vulkan.VulkanStateSkip.beginBench();
	private final long[] startServer = com.butter.opt.server.ServerTweaks.beginBench();
	private final long[] startSleep = com.butter.opt.server.BlockEntitySleep.beginBench();
	private final long[] startSolid = com.butter.opt.server.SolidEntityIndex.beginBench();
	private final long[] startBlockCol = com.butter.opt.server.BlockCollisionTweaks.beginBench();
	private final long[] startHopper = com.butter.opt.server.ContainerEntityIndex.beginBench();
	private final long[] startHopperSleep = com.butter.opt.server.HopperSleep.beginBench();
	private final long[] startBrain = com.butter.opt.server.BrainTweaks.beginBench();
	private final long[] startPath = com.butter.opt.server.PathTweaks.beginBench();
	private final long[] startPoi = com.butter.opt.server.PoiTweaks.beginBench();
	private final long[] startSensors = com.butter.opt.server.SensorTweaks.beginBench();
	private final long[] startGoals = com.butter.opt.server.GoalTweaks.beginBench();
	private final long[] startRandomTicks = com.butter.opt.server.RandomTickTweaks.beginBench();
	private final long[] startItemMerge = com.butter.opt.server.ItemMergeTweaks.beginBench();
	private final long[] startExplosions = com.butter.opt.server.ExplosionTweaks.beginBench();
	private final long[] startExposure = com.butter.opt.server.ExplosionExposure.beginBench();
	private final long[] startFluids = com.butter.opt.server.FluidTweaks.beginBench();
	private final long[] startSpawning = com.butter.opt.server.SpawnTweaks.beginBench();

	private static boolean resetBuildTracker() {
		SectionBuildTracker.beginBench();
		return true;
	}
	private final AllocationProfiler.Session allocSession;
	private String allocText = "";
	private final long startPrewarmNanos;
	private final int startPrewarmFailures;
	private final Consumer<BenchmarkReport> onComplete;
	private final List<Long> frameTimesNanos = new ArrayList<>(2048);
	private final List<long[]> framePhases = new ArrayList<>(2048);
	/** A frame counts as a spike above this multiple of the run's average frame time. */
	private static final double SPIKE_FACTOR = 2.0;
	private static final int WORST_FRAMES_REPORTED = 3;

	private long totalChunkNanos = 0L;
	private long totalVisibilityNanos = 0L;
	private long totalBlockEntityNanos = 0L;
	private long worstFrameNanos = 0L;
	private long sumFrameNanos = 0L;
	private volatile boolean completed = false;

	public ButterBenchmark(Consumer<BenchmarkReport> onComplete) {
		this(onComplete, false);
	}

	/** @param quiet no report files will be written, so the JFR allocation sampling is skipped */
	public ButterBenchmark(Consumer<BenchmarkReport> onComplete, boolean quiet) {
		this.allocSession = AllocationProfiler.getInstance().begin(!quiet);
		this.startTimeNanos = System.nanoTime();
		this.startDiagnostics = ButterDiagnostics.getInstance().captureSnapshot();
		this.startTickCulled = com.butter.opt.entities.EntityOcclusionCuller.getInstance().getTickCulledCount();
		this.startRenderCulled = com.butter.opt.entities.EntityOcclusionCuller.getInstance().getRenderCulledCount();
		this.startAnimateSkipped = com.butter.opt.pacing.AnimateTickBudget.getInstance().getSkippedSamples();
		this.startFacingCulled = com.butter.opt.chunk.region.TerrainRenderRegionManager.getInstance().getFacingQuadsCulled();
		this.startFacingDrawn = com.butter.opt.chunk.region.TerrainRenderRegionManager.getInstance().getFacingQuadsDrawn();
		for (com.butter.opt.gui.HudElementCache.ElementStats s : com.butter.opt.gui.HudElementCache.getInstance().snapshot()) {
			startHud.put(s.id(), s);
		}
		EntityExtractProfiler.getInstance().resetWindowMax();
		EntityExtractProfiler.TICKS.resetWindowMax();
		for (EntityExtractProfiler.TypeStats s : EntityExtractProfiler.getInstance().snapshot()) {
			startEntities.put((s.blockEntity() ? "be:" : "e:") + s.label(), s);
		}
		for (EntityExtractProfiler.TypeStats s : EntityExtractProfiler.TICKS.snapshot()) {
			startTicks.put("e:" + s.label(), s);
		}
		this.startPrewarmed = com.butter.opt.entities.EntityModelPrewarmer.getInstance().getWarmedCount();
		this.startPrewarmNanos = com.butter.opt.entities.EntityModelPrewarmer.getInstance().getSpentNanos();
		this.startPrewarmFailures = com.butter.opt.entities.EntityModelPrewarmer.getInstance().getFailureCount();
		this.onComplete = onComplete;
	}

	public boolean isRunning() {
		return !completed;
	}

	public boolean isExpired() {
		return !completed && (System.nanoTime() - startTimeNanos) >= DURATION_NANOS;
	}

	public double getRemainingSeconds() {
		long remaining = DURATION_NANOS - (System.nanoTime() - startTimeNanos);
		return Math.max(0.0, remaining / 1_000_000_000.0);
	}

	/**
	 * Records a single frame's measurements and returns {@code true} when the 15s window completes.
	 */
	public boolean onFrameSample(long frameNanos, long chunkNanos, long visibilityNanos, long blockEntityNanos, long[] phaseNanos) {
		if (completed) {
			return false;
		}
		frameTimesNanos.add(frameNanos);
		framePhases.add(phaseNanos != null ? phaseNanos : new long[FramePhase.COUNT]);
		sumFrameNanos += frameNanos;
		if (frameNanos > worstFrameNanos) {
			worstFrameNanos = frameNanos;
		}
		totalChunkNanos += chunkNanos;
		totalVisibilityNanos += visibilityNanos;
		totalBlockEntityNanos += blockEntityNanos;

		return (System.nanoTime() - startTimeNanos) >= DURATION_NANOS;
	}

	public void completeAndDispatch() {
		if (completed) {
			return;
		}
		completed = true;
		BenchmarkReport report = buildReport();
		if (onComplete != null) {
			onComplete.accept(report);
		}
	}

	private BenchmarkReport buildReport() {
		int n = frameTimesNanos.size();
		long elapsedNanos = Math.max(1L, System.nanoTime() - startTimeNanos);
		double elapsedSeconds = elapsedNanos / 1_000_000_000.0;
		String fileBaseName = "bench-" + FILE_TIME_FMT.format(LocalDateTime.now());
		allocText = AllocationProfiler.getInstance().finish(allocSession, n, fileBaseName);

		ButterDiagnostics.Delta diagDelta = ButterDiagnostics.getInstance()
			.captureSnapshot()
			.deltaSince(startDiagnostics);

		if (n == 0) {
			return new BenchmarkReport(
				0, elapsedSeconds, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, diagDelta, fileBaseName,
				PhaseBreakdown.EMPTY
			);
		}

		double avgFrameMs = (sumFrameNanos / (double) n) / 1_000_000.0;
		double avgFps = avgFrameMs > 0.0 ? 1000.0 / avgFrameMs : 0.0;
		double worstFrameMs = worstFrameNanos / 1_000_000.0;

		long[] sorted = new long[n];
		for (int i = 0; i < n; i++) {
			sorted[i] = frameTimesNanos.get(i);
		}
		Arrays.sort(sorted);

		int onePercentCount = Math.max(1, (int) Math.ceil(n * 0.01));
		long onePercentSum = 0L;
		for (int i = n - onePercentCount; i < n; i++) {
			onePercentSum += sorted[i];
		}
		double onePercentMeanMs = (onePercentSum / (double) onePercentCount) / 1_000_000.0;
		double onePercentLowFps = onePercentMeanMs > 0.0 ? 1000.0 / onePercentMeanMs : 0.0;

		int pointOnePercentCount = Math.max(1, (int) Math.ceil(n * 0.001));
		long pointOnePercentSum = 0L;
		for (int i = n - pointOnePercentCount; i < n; i++) {
			pointOnePercentSum += sorted[i];
		}
		double pointOnePercentMeanMs = (pointOnePercentSum / (double) pointOnePercentCount) / 1_000_000.0;
		double zeroPointOnePercentLowFps = pointOnePercentMeanMs > 0.0 ? 1000.0 / pointOnePercentMeanMs : 0.0;

		double p95FrameTimeMs = sorted[Math.min(n - 1, (int) Math.floor(n * 0.95))] / 1_000_000.0;
		double p99FrameTimeMs = sorted[Math.min(n - 1, (int) Math.floor(n * 0.99))] / 1_000_000.0;

		double totalChunkMs = totalChunkNanos / 1_000_000.0;
		double totalVisibilityMs = totalVisibilityNanos / 1_000_000.0;
		double totalBlockEntityMs = totalBlockEntityNanos / 1_000_000.0;

		return new BenchmarkReport(
			n,
			elapsedSeconds,
			avgFps,
			onePercentLowFps,
			zeroPointOnePercentLowFps,
			avgFrameMs,
			p95FrameTimeMs,
			p99FrameTimeMs,
			worstFrameMs,
			totalChunkMs / n,
			totalVisibilityMs / n,
			totalBlockEntityMs / n,
			totalChunkMs,
			totalVisibilityMs,
			totalBlockEntityMs,
			diagDelta,
			fileBaseName,
			buildPhaseBreakdown(sumFrameNanos / (double) n)
		);
	}

	/**
	 * Averages each phase over all frames and over spike frames (above {@link #SPIKE_FACTOR}×
	 * the run's average), and keeps the full breakdown of the worst frames.
	 */
	private PhaseBreakdown buildPhaseBreakdown(double avgFrameNanos) {
		int n = frameTimesNanos.size();
		double threshold = avgFrameNanos * SPIKE_FACTOR;
		double[] allSum = new double[FramePhase.COUNT];
		double[] spikeSum = new double[FramePhase.COUNT];
		double spikeFrameSum = 0.0;
		double allOther = 0.0;
		double spikeOther = 0.0;
		int spikes = 0;
		Integer[] order = new Integer[n];
		for (int i = 0; i < n; i++) {
			order[i] = i;
			long frame = frameTimesNanos.get(i);
			long[] p = framePhases.get(i);
			boolean spike = frame > threshold;
			long top = 0L;
			for (int k = 0; k < FramePhase.COUNT; k++) {
				allSum[k] += p[k];
				if (spike) {
					spikeSum[k] += p[k];
				}
				if (FramePhase.VALUES[k].isTopLevel()) {
					top += p[k];
				}
			}
			long other = Math.max(0L, frame - top);
			allOther += other;
			if (spike) {
				spikes++;
				spikeFrameSum += frame;
				spikeOther += other;
			}
		}
		double[] allAvgMs = new double[FramePhase.COUNT];
		double[] spikeAvgMs = new double[FramePhase.COUNT];
		for (int k = 0; k < FramePhase.COUNT; k++) {
			allAvgMs[k] = allSum[k] / n / 1_000_000.0;
			spikeAvgMs[k] = spikes > 0 ? spikeSum[k] / spikes / 1_000_000.0 : 0.0;
		}

		java.util.Arrays.sort(order, (a, b) -> Long.compare(frameTimesNanos.get(b), frameTimesNanos.get(a)));
		int worstCount = Math.min(WORST_FRAMES_REPORTED, n);
		List<WorstFrame> worst = new ArrayList<>(worstCount);
		for (int w = 0; w < worstCount; w++) {
			int idx = order[w];
			long frame = frameTimesNanos.get(idx);
			long[] p = framePhases.get(idx);
			double[] ms = new double[FramePhase.COUNT];
			long top = 0L;
			for (int k = 0; k < FramePhase.COUNT; k++) {
				ms[k] = p[k] / 1_000_000.0;
				if (FramePhase.VALUES[k].isTopLevel()) {
					top += p[k];
				}
			}
			worst.add(new WorstFrame(idx, frame / 1_000_000.0, ms, Math.max(0L, frame - top) / 1_000_000.0));
		}

		return new PhaseBreakdown(
			threshold / 1_000_000.0,
			spikes,
			spikes > 0 ? spikeFrameSum / spikes / 1_000_000.0 : 0.0,
			allAvgMs,
			spikeAvgMs,
			allOther / n / 1_000_000.0,
			spikes > 0 ? spikeOther / spikes / 1_000_000.0 : 0.0,
			worst,
			ButterMetrics.getInstance().getBenchmarkPhaseCalls(),
			com.butter.opt.entities.EntityOcclusionCuller.getInstance().getTickCulledCount() - startTickCulled,
			com.butter.opt.entities.EntityOcclusionCuller.getInstance().getRenderCulledCount() - startRenderCulled,
			com.butter.opt.pacing.AnimateTickBudget.getInstance().getSkippedSamples() - startAnimateSkipped,
			com.butter.opt.chunk.region.TerrainRenderRegionManager.getInstance().getFacingQuadsCulled() - startFacingCulled,
			com.butter.opt.chunk.region.TerrainRenderRegionManager.getInstance().getFacingQuadsDrawn() - startFacingDrawn,
			hudSummary()
				+ typeSummary(EntityExtractProfiler.getInstance(), startEntities, "Extraction by type")
				+ typeSummary(EntityExtractProfiler.TICKS, startTicks, "Ticks by type")
				+ String.format(Locale.ROOT, "Model warm-up -> types warmed up (whole session): %d | in this run: %d | failed in this run: %d | time spent in this run: %.1f ms%n",
					com.butter.opt.entities.EntityModelPrewarmer.getInstance().getWarmedCount(),
					com.butter.opt.entities.EntityModelPrewarmer.getInstance().getWarmedCount() - startPrewarmed,
					com.butter.opt.entities.EntityModelPrewarmer.getInstance().getFailureCount() - startPrewarmFailures,
					(com.butter.opt.entities.EntityModelPrewarmer.getInstance().getSpentNanos() - startPrewarmNanos) / 1e6)
				+ TerrainGpuStats.getInstance().snapshot().minus(startGpu).toText(terrainVertexBytes(), frameTimesNanos.size())
				+ com.butter.opt.chunk.mesh.FrapiFastLane.statsText(com.butter.opt.chunk.mesh.FrapiFastLane.snapshot().minus(startFrapi))
				+ com.butter.opt.chunk.vertex.CompactTerrainCodec.statsText(startCompact)
				+ com.butter.opt.visibility.gpu.GpuOcclusionCuller.getInstance().statsText(startGpuCull, frameTimesNanos.size())
				+ com.butter.opt.visibility.occlusion.HiZOcclusion.getInstance().statsText(startHiZ, frameTimesNanos.size())
				+ com.butter.opt.render.direct.DirectVertexWriter.statsText(startDirect, frameTimesNanos.size())
				+ com.butter.opt.render.item.ItemSideStrips.statsText()
				+ com.butter.opt.render.shadow.EntityShadows.statsText(startShadows, frameTimesNanos.size())
				+ com.butter.opt.chunk.layer.ForcedTranslucentDowngrade.statsText()
				+ com.butter.opt.chunk.mesh.LeanMeshCulling.statsText()
				+ com.butter.opt.visibility.FogSectionCulling.statsText(startFog)
				+ SectionBuildTracker.statsText()
				+ com.butter.opt.pacing.PacketPacing.statsText(startNet, frameTimesNanos.size())
				+ com.butter.opt.entities.display.DisplayEntityRetry.statsText(startDisplay)
				+ com.butter.opt.render.pipeline.PipelineWarmup.statsText(startPipelines)
				+ com.butter.opt.render.pipeline.VulkanPipelineDiskCache.statsText()
				+ com.butter.opt.render.vulkan.VulkanStateSkip.statsText(startVkState)
				+ com.butter.opt.server.ServerTweaks.statsText(startServer)
				+ com.butter.opt.server.BlockEntitySleep.statsText(startSleep)
				+ com.butter.opt.server.SolidEntityIndex.statsText(startSolid)
				+ com.butter.opt.server.BlockCollisionTweaks.statsText(startBlockCol)
				+ com.butter.opt.server.ContainerEntityIndex.statsText(startHopper)
				+ com.butter.opt.server.HopperSleep.statsText(startHopperSleep)
				+ com.butter.opt.server.BrainTweaks.statsText(startBrain)
				+ com.butter.opt.server.PathTweaks.statsText(startPath)
				+ com.butter.opt.server.PoiTweaks.statsText(startPoi)
				+ com.butter.opt.server.SensorTweaks.statsText(startSensors)
				+ com.butter.opt.server.GoalTweaks.statsText(startGoals)
				+ com.butter.opt.server.RandomTickTweaks.statsText(startRandomTicks)
				+ com.butter.opt.server.ItemMergeTweaks.statsText(startItemMerge)
				+ com.butter.opt.server.ExplosionTweaks.statsText(startExplosions)
				+ com.butter.opt.server.ExplosionExposure.statsText(startExposure)
				+ com.butter.opt.server.FluidTweaks.statsText(startFluids)
				+ com.butter.opt.server.SpawnTweaks.statsText(startSpawning)
				+ gcText()
				+ allocText
				+ translucencyText()
				+ String.format(Locale.ROOT, "Block entities dropped after the extraction (when another mod does it): %d%n",
					com.butter.opt.entities.BlockEntityCuller.getInstance().getPostFilteredDrops() - startBePostFiltered)
				+ com.butter.metrics.ModCostTracker.getInstance().snapshot().minus(startModCosts).toText(frameTimesNanos.size(), 15)
		);
	}

	/** Per-type entity and block entity extraction cost during the run. */
	private static String typeSummary(EntityExtractProfiler profiler, java.util.Map<String, EntityExtractProfiler.TypeStats> start, String title) {
		java.util.List<EntityExtractProfiler.TypeStats> deltas = new java.util.ArrayList<>();
		long slow = 0;
		for (EntityExtractProfiler.TypeStats s : profiler.snapshot()) {
			EntityExtractProfiler.TypeStats b = start.get((s.blockEntity() ? "be:" : "e:") + s.label());
			long count = s.count() - (b != null ? b.count() : 0);
			if (count <= 0) {
				continue;
			}
			long slowCount = s.slowCount() - (b != null ? b.slowCount() : 0);
			slow += slowCount;
			// worst single call inside this run (the profiler window is reset when the run starts)
			deltas.add(new EntityExtractProfiler.TypeStats(s.label(), s.blockEntity(), count,
				s.totalNanos() - (b != null ? b.totalNanos() : 0), s.windowMaxNanos(), s.windowMaxNanos(), slowCount));
		}
		deltas.sort((x, y) -> Long.compare(y.totalNanos(), x.totalNanos()));
		StringBuilder sb = new StringBuilder();
		sb.append(String.format(Locale.ROOT, "%s -> types: %d | over 4 ms: %d (details in latest.log)%n", title, deltas.size(), slow));
		int shown = 0;
		for (EntityExtractProfiler.TypeStats d : deltas) {
			if (shown++ >= 10) {
				break;
			}
			sb.append(String.format(Locale.ROOT, "  %-3s %-44s total %8.1f ms  average %6.3f ms  worst %7.2f ms  x%-7d >4ms: %d%n",
				d.blockEntity() ? "BE" : "E", d.label(), d.totalNanos() / 1e6, d.totalNanos() / 1e6 / d.count(), d.maxNanos() / 1e6, d.count(), d.slowCount()));
		}
		return sb.toString();
	}

	/** Per-element HUD extraction cost during the run, most expensive first. */
	private String hudSummary() {
		java.util.List<String[]> rows = new java.util.ArrayList<>();
		long live = 0, replays = 0;
		java.util.List<com.butter.opt.gui.HudElementCache.ElementStats> deltas = new java.util.ArrayList<>();
		for (com.butter.opt.gui.HudElementCache.ElementStats s : com.butter.opt.gui.HudElementCache.getInstance().snapshot()) {
			com.butter.opt.gui.HudElementCache.ElementStats b = startHud.get(s.id());
			long runs = s.liveRuns() - (b != null ? b.liveRuns() : 0);
			long nanos = s.liveNanos() - (b != null ? b.liveNanos() : 0);
			long rep = s.replays() - (b != null ? b.replays() : 0);
			if (runs + rep == 0) {
				continue;
			}
			live += runs;
			replays += rep;
			deltas.add(new com.butter.opt.gui.HudElementCache.ElementStats(s.id(), runs, nanos, rep, s.cacheable()));
		}
		deltas.sort((x, y) -> Long.compare(y.liveNanos(), x.liveNanos()));
		StringBuilder sb = new StringBuilder();
		sb.append(String.format(Locale.ROOT, "HUD -> elements: %d | drawn anew: %d | reused: %d (%.1f%%)%n",
			deltas.size(), live, replays, live + replays > 0 ? replays * 100.0 / (live + replays) : 0.0));
		int shown = 0;
		for (com.butter.opt.gui.HudElementCache.ElementStats d : deltas) {
			if (shown++ >= 8) {
				break;
			}
			sb.append(String.format(Locale.ROOT, "  %-48s %7.3f ms each  total %8.1f ms  reused %6d%s%n",
				d.id(), d.avgLiveMillis(), d.liveNanos() / 1_000_000.0, d.replays(), d.cacheable() ? "" : "  (not cached: PiP/blur)"));
		}
		return sb.toString();
	}

	/** One of the worst frames of the run, with its per-phase times. */
	public record WorstFrame(int frameIndex, double frameMs, double[] phaseMs, double otherMs) {
	}

	/** Per-phase averages over all frames and over spike frames, plus the worst frames. */
	public record PhaseBreakdown(
		double spikeThresholdMs,
		int spikeFrames,
		double spikeAvgFrameMs,
		double[] allAvgMs,
		double[] spikeAvgMs,
		double allOtherMs,
		double spikeOtherMs,
		List<WorstFrame> worstFrames,
		long[] phaseCalls,
		long entityTicksCulled,
		long entityRendersCulled,
		long animateSamplesSkipped,
		long facingQuadsCulled,
		long facingQuadsDrawn,
		String hudSummary
	) {
		static final PhaseBreakdown EMPTY = new PhaseBreakdown(
			0.0, 0, 0.0, new double[FramePhase.COUNT], new double[FramePhase.COUNT], 0.0, 0.0, List.of(), new long[FramePhase.COUNT], 0L, 0L, 0L, 0L, 0L, ""
		);

		/** Plain-text table: phase, all-frames average, spike average, then each worst frame. */
		public String toText() {
			StringBuilder sb = new StringBuilder();
			sb.append(String.format(Locale.ROOT,
				"--- Frame phases (average of all frames | average of the %d spikes >%.1f ms, %.1f ms each) ---%n",
				spikeFrames, spikeThresholdMs, spikeAvgFrameMs));
			sb.append(String.format(Locale.ROOT, "%-34s %9s %9s %9s", "Phase", "all", "spikes", "calls"));
			for (WorstFrame w : worstFrames) {
				sb.append(String.format(Locale.ROOT, " %11s", String.format(Locale.ROOT, "#%d %.0fms", w.frameIndex(), w.frameMs())));
			}
			sb.append(System.lineSeparator());
			for (int k = 0; k < FramePhase.COUNT; k++) {
				appendRow(sb, FramePhase.VALUES[k].label(), allAvgMs[k], spikeAvgMs[k], k);
				if (k == FramePhase.FPS_LIMIT.ordinal()) {
					appendRow(sb, "Other (outside the phases)", allOtherMs, spikeOtherMs, -1);
				}
			}
			StringBuilder silent = new StringBuilder();
			for (FramePhase phase : FramePhase.VALUES) {
				if (phase.isHooked() && phaseCalls[phase.ordinal()] == 0L) {
					silent.append(silent.isEmpty() ? "" : ", ").append(phase.label().trim());
				}
			}
			if (!silent.isEmpty()) {
				sb.append("Hooks that never fired (not measured, which is not the same as no time): ")
					.append(silent)
					.append(System.lineSeparator());
			}
			sb.append(String.format(Locale.ROOT,
				"Occlusion culling -> entity ticks skipped: %d | entities not drawn: %d | animateTick samples skipped: %d%n",
				entityTicksCulled, entityRendersCulled, animateSamplesSkipped));
			long facingTotal = facingQuadsCulled + facingQuadsDrawn;
			sb.append(String.format(Locale.ROOT,
				"Facing culling -> quads culled: %d of %d (%.1f%%) in the frames that rebuilt the commands%n",
				facingQuadsCulled, facingTotal, facingTotal > 0 ? facingQuadsCulled * 100.0 / facingTotal : 0.0));
			sb.append(hudSummary);
			return sb.toString();
		}

		private void appendRow(StringBuilder sb, String label, double all, double spike, int phaseIdx) {
			String calls = phaseIdx < 0 || !FramePhase.VALUES[phaseIdx].isHooked()
				? "-"
				: Long.toString(phaseCalls[phaseIdx]);
			sb.append(String.format(Locale.ROOT, "%-34s %9.3f %9.3f %9s", label, all, spike, calls));
			for (WorstFrame w : worstFrames) {
				double v = phaseIdx < 0 ? w.otherMs() : w.phaseMs()[phaseIdx];
				sb.append(String.format(Locale.ROOT, " %11.2f", v));
			}
			sb.append(System.lineSeparator());
		}

		/** The top-level phase (or "other") taking the most time on spike frames, for the chat summary. */
		public String dominantSpikePhase() {
			String best = "—";
			double bestMs = -1.0;
			for (FramePhase phase : FramePhase.VALUES) {
				if (phase.isTopLevel() && spikeAvgMs[phase.ordinal()] > bestMs) {
					bestMs = spikeAvgMs[phase.ordinal()];
					best = phase.label().trim();
				}
			}
			if (spikeOtherMs > bestMs) {
				bestMs = spikeOtherMs;
				best = "Other";
			}
			return String.format(Locale.ROOT, "%s (%.1f of %.1f ms)", best, Math.max(0.0, bestMs), spikeAvgFrameMs);
		}
	}

	/** {pause collections, pause millis} over the collectors that stop the game (not concurrent cycles). */
	private static long[] gcPauseTotals() {
		long count = 0L;
		long millis = 0L;
		try {
			for (java.lang.management.GarbageCollectorMXBean bean : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
				String name = bean.getName();
				if (name.contains("Concurrent") || name.contains("Cycles")) {
					continue;
				}
				count += Math.max(0L, bean.getCollectionCount());
				millis += Math.max(0L, bean.getCollectionTime());
			}
		} catch (Throwable ignored) {
		}
		return new long[] {count, millis};
	}

	/**
	 * Which collector the game runs with, heap size and pauses during the run. Pauses that land in a frame show up as its
	 * spike. No collector is recommended: one with shorter pauses can cost far more FPS than the pauses did.
	 */
	private String gcText() {
		try {
			StringBuilder names = new StringBuilder();
			for (java.lang.management.GarbageCollectorMXBean bean : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
				if (names.length() > 0) {
					names.append(", ");
				}
				names.append(bean.getName());
			}
			long[] now = gcPauseTotals();
			long count = now[0] - startGc[0];
			long millis = now[1] - startGc[1];
			double avg = count > 0 ? (double) millis / count : 0.0;
			double seconds = Math.max(1e-3, (System.nanoTime() - startTimeNanos) / 1e9);
			long heapMb = Runtime.getRuntime().maxMemory() >> 20;
			double perSecond = count / seconds;
			String hint = "";
			if (perSecond >= 1.5 && heapMb < 6144) {
				hint = " -> many collections in a small heap: with -Xmx6G or more the collector runs less often";
			} else if (perSecond >= 1.5) {
				hint = " -> many collections: this run's allocations file shows what allocates the most";
			}
			StringBuilder flags = new StringBuilder();
			for (String arg : java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments()) {
				if (arg.startsWith("-Xmx") || arg.startsWith("-Xms") || arg.startsWith("-XX:+Use") || arg.startsWith("-XX:MaxGCPauseMillis")
					|| arg.startsWith("-XX:+ZGenerational") || arg.startsWith("-XX:G1")) {
					flags.append(flags.length() > 0 ? " " : "").append(arg);
				}
			}
			return String.format(Locale.ROOT, "JVM -> collector: %s | max heap: %d MB | arguments: %s | pauses in this run: %d (%.1f per second, %.1f ms on average, %d ms in total)%s%n",
				names, heapMb, flags.length() > 0 ? flags : "(default)", count, perSecond, avg, millis, hint);
		} catch (Throwable t) {
			return "";
		}
	}

	private String translucencyText() {
		try {
			com.butter.opt.translucency.AsyncTranslucencySorter sorter = com.butter.opt.translucency.AsyncTranslucencySorter.getInstance();
			com.butter.opt.translucency.AsyncTranslucencySorter.Stats d = sorter.stats().minus(startTranslucency);
			int[] classes = sorter.classCounts();
			long sorts = d.insertionSorts() + d.radixSorts() + d.topoSorts();
			double avgUs = sorts > 0 ? d.sortNanos() / 1e3 / sorts : 0.0;
			return String.format(Locale.ROOT,
				"Translucent sorting (sections) -> no order needed: %d | by plane: %d (topological: %d) | by distance: %d%n"
					+ "Translucent sorting (this run) -> triggered by plane: %d (%d vanilla would miss) | by distance: %d | avoided: %d by plane, %d by distance | put off: %d%n"
					+ "Translucent sorting (cost) -> %d sorts (%d topological, %d on an axis, %d radix, %d insertion, %d cycles sorted by distance) | %d quads | %.1f µs on average, on the workers%n",
				classes[0], classes[1], classes[3], classes[2],
				d.planeTriggers(), d.forcedResorts(), d.distanceTriggers(), d.skippedStatic(), d.skippedDynamic(), d.deferred(),
				sorts + d.topoCycles(), d.topoSorts(), d.axisSorts(), d.radixSorts(), d.insertionSorts(), d.topoCycles(),
				d.sortedQuads(), avgUs);
		} catch (Throwable t) {
			return "";
		}
	}

	private static int terrainVertexBytes() {
		try {
			return com.butter.opt.chunk.vertex.CompactTerrainCodec.regionStride();
		} catch (Throwable t) {
			return 28;
		}
	}

	private static String resolveButterVersion() {
		try {
			return FabricLoader.getInstance()
				.getModContainer("butter")
				.map(c -> c.getMetadata().getVersion().getFriendlyString())
				.orElse("unknown");
		} catch (Throwable ignored) {
			return "unknown";
		}
	}

	/**
	 * Immutable summary produced at the end of a 15-second deterministic Butter benchmark run.
	 */
	public record BenchmarkReport(
		int totalFrames,
		double elapsedSeconds,
		double averageFps,
		double onePercentLowFps,
		double zeroPointOnePercentLowFps,
		double averageFrameTimeMs,
		double p95FrameTimeMs,
		double p99FrameTimeMs,
		double worstFrameTimeMs,
		double avgChunkMs,
		double avgVisibilityMs,
		double avgBlockEntityMs,
		double totalChunkMs,
		double totalVisibilityMs,
		double totalBlockEntityMs,
		ButterDiagnostics.Delta diagnostics,
		String reportFileName,
		PhaseBreakdown phases
	) {
		public String toLogReport() {
			String profile = ButterConfigManager.get().general.profile.getDisplayName();
			ButterDiagnostics.Delta d = diagnostics != null ? diagnostics : ButterDiagnostics.Delta.EMPTY;
			return String.format(
				Locale.ROOT,
				"""
				==================== Butter Benchmark Report ====================
				Version / Profile       : Butter %s | %s
				Duration / Frames       : %.2f s (%d frames)
				FPS (avg / 1%% / 0.1%%)   : %.1f | %.1f | %.1f FPS
				Frame time (avg/p95/p99): %.2f | %.2f | %.2f ms (worst: %.2f ms)
				Chunks (avg / total)    : %.3f ms/frame (%.1f ms total)
				Visibility (avg / total): %.3f ms/frame (%.1f ms total)
				Block entities (avg/tot): %.3f ms/frame (%.1f ms total)
				--- Counters during the run ---
				Drawn by Butter         : %d sections | %d regions | %d multi-draw batches
				Drawn by the game       : %d frames | Fallbacks: %d
				Sections built          : %d (%d fast path, %d with mod blocks, %d by the game; stopped: %s) | %d faces culled | %d quads of mod blocks
				Compact vertices        : %d written | Blocks left out below the feet: %d
				Covered faces, total    : %d | Visible sections: %d checked, %d dropped
				Regions                 : %d grouped frames | %d reused | %.2f ms in total
				Cache hits              : %d block states | %d ambient occlusion and fluids
				Translucent sorting     : %d scheduled | %d not needed (%d by threshold) | %d put off | %d index uploads
				Left out                : %d block entities | %d distant entities | %d particles | %d repeated rebuilds
				GPU buffers             : %d segments | %d reused (%d KB)
				Saved as                : config/butter-benchmarks/%s (.json / .txt)
				=================================================================
				""",
				resolveButterVersion(),
				profile,
				elapsedSeconds,
				totalFrames,
				averageFps,
				onePercentLowFps,
				zeroPointOnePercentLowFps,
				averageFrameTimeMs,
				p95FrameTimeMs,
				p99FrameTimeMs,
				worstFrameTimeMs,
				avgChunkMs,
				totalChunkMs,
				avgVisibilityMs,
				totalVisibilityMs,
				avgBlockEntityMs,
				totalBlockEntityMs,
				d.sectionsRenderedByButter(),
				d.regionsDrawn(),
				d.multiDrawBatches(),
				d.vanillaChunkFallbackCount(),
				d.fallbacksTriggered(),
				d.meshedSections(),
				d.fastMeshedSections(),
				d.delegatedCustomSections(),
				d.vanillaCompilerFallbacks(),
				d.mesherFallbackTripped() ? "YES" : "NO",
				d.culledBlockFaces(),
				d.customModelQuads(),
				d.compactVerticesWritten(),
				d.belowFeetSkippedBlocks(),
				d.omittedFaces(),
				d.sectionsVisited(),
				d.sectionsCulledByVisGraph(),
				d.regionGroupedFrames(),
				d.regionFastPathHits(),
				d.hotPathNanos() / 1_000_000.0,
				d.contiguousBlockStateHits(),
				d.aoCacheHits(),
				d.translucentSortsScheduled(),
				d.translucentSortsSkippedByTrigger(),
				d.translucentSortsSkipped(),
				d.translucentSortsDeferred(),
				d.translucentIndexUploads(),
				d.culledBlockEntities(),
				d.culledDistantEntities(),
				d.skippedParticleUpdates(),
				d.debouncedSectionRebuilds(),
				d.arenaActiveSegments(),
				d.arenaReusedAllocations(),
				d.arenaAllocatedKb(),
				reportFileName
			) + (phases != null ? phases.toText() : "");
		}

		public String toJsonReport() {
			ButterDiagnostics.Delta d = diagnostics != null ? diagnostics : ButterDiagnostics.Delta.EMPTY;
			Map<String, Object> root = new LinkedHashMap<>();
			root.put("timestampUtc", Instant.now().toString());
			root.put("modVersion", resolveButterVersion());
			root.put("profile", ButterConfigManager.get().general.profile.name());
			root.put("detectedCompatMods", ModCompatDetector.getInstance().getDetectedModNames());
			root.put("elapsedSeconds", elapsedSeconds);
			root.put("totalFrames", totalFrames);

			Map<String, Object> fps = new LinkedHashMap<>();
			fps.put("average", averageFps);
			fps.put("onePercentLow", onePercentLowFps);
			fps.put("zeroPointOnePercentLow", zeroPointOnePercentLowFps);
			root.put("fps", fps);

			Map<String, Object> frameTimeMs = new LinkedHashMap<>();
			frameTimeMs.put("average", averageFrameTimeMs);
			frameTimeMs.put("p95", p95FrameTimeMs);
			frameTimeMs.put("p99", p99FrameTimeMs);
			frameTimeMs.put("worst", worstFrameTimeMs);
			root.put("frameTimeMs", frameTimeMs);

			Map<String, Object> subsystemsMs = new LinkedHashMap<>();
			subsystemsMs.put("avgChunkMs", avgChunkMs);
			subsystemsMs.put("avgVisibilityMs", avgVisibilityMs);
			subsystemsMs.put("avgBlockEntityMs", avgBlockEntityMs);
			subsystemsMs.put("totalChunkMs", totalChunkMs);
			subsystemsMs.put("totalVisibilityMs", totalVisibilityMs);
			subsystemsMs.put("totalBlockEntityMs", totalBlockEntityMs);
			root.put("subsystemsMs", subsystemsMs);

			if (phases != null) {
				Map<String, Object> phaseMap = new LinkedHashMap<>();
				phaseMap.put("spikeThresholdMs", phases.spikeThresholdMs());
				phaseMap.put("spikeFrames", phases.spikeFrames());
				phaseMap.put("spikeAvgFrameMs", phases.spikeAvgFrameMs());
				Map<String, Object> all = new LinkedHashMap<>();
				Map<String, Object> spike = new LinkedHashMap<>();
				for (FramePhase phase : FramePhase.VALUES) {
					all.put(phase.name(), phases.allAvgMs()[phase.ordinal()]);
					spike.put(phase.name(), phases.spikeAvgMs()[phase.ordinal()]);
				}
				all.put("OTHER", phases.allOtherMs());
				spike.put("OTHER", phases.spikeOtherMs());
				phaseMap.put("avgMsAllFrames", all);
				phaseMap.put("avgMsSpikeFrames", spike);
				Map<String, Object> calls = new LinkedHashMap<>();
				for (FramePhase phase : FramePhase.VALUES) {
					if (phase.isHooked()) {
						calls.put(phase.name(), phases.phaseCalls()[phase.ordinal()]);
					}
				}
				phaseMap.put("hookCalls", calls);
				List<Map<String, Object>> worstList = new ArrayList<>();
				for (WorstFrame w : phases.worstFrames()) {
					Map<String, Object> wm = new LinkedHashMap<>();
					wm.put("frameIndex", w.frameIndex());
					wm.put("frameMs", w.frameMs());
					for (FramePhase phase : FramePhase.VALUES) {
						wm.put(phase.name(), w.phaseMs()[phase.ordinal()]);
					}
					wm.put("OTHER", w.otherMs());
					worstList.add(wm);
				}
				phaseMap.put("worstFrames", worstList);
				root.put("framePhases", phaseMap);
			}
			root.put("diagnosticsDelta", d);
			return PRETTY_GSON.toJson(root);
		}

		public void saveReportsToDiskAsync() {
			final String jsonPayload = toJsonReport();
			final String textPayload = toLogReport();
			final String baseName = (reportFileName != null && !reportFileName.isBlank())
				? reportFileName
				: "bench-report";
			CompletableFuture.runAsync(() -> {
				try {
					Path dir = FabricLoader.getInstance().getConfigDir().resolve("butter-benchmarks");
					Files.createDirectories(dir);
					Files.writeString(dir.resolve(baseName + ".json"), jsonPayload, StandardCharsets.UTF_8);
					Files.writeString(dir.resolve(baseName + ".txt"), textPayload, StandardCharsets.UTF_8);
					ButterClientMod.LOGGER.info("[Butter] Benchmark reports saved to {}", dir.toAbsolutePath());
				} catch (Throwable t) {
					ButterClientMod.LOGGER.warn("[Butter] Failed to save benchmark reports to disk.", t);
				}
			});
		}

		public List<Component> toChatLines() {
			ButterDiagnostics.Delta d = diagnostics != null ? diagnostics : ButterDiagnostics.Delta.EMPTY;
			return List.of(
				Component.translatable("butter.bench.title").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD),
				Component.translatable(
					"butter.bench.fps_line",
					String.format(Locale.ROOT, "%.1f", averageFps),
					String.format(Locale.ROOT, "%.1f", onePercentLowFps),
					String.format(Locale.ROOT, "%.1f", zeroPointOnePercentLowFps),
					Integer.toString(totalFrames)
				).withStyle(ChatFormatting.GREEN),
				Component.translatable(
					"butter.bench.ft_line",
					String.format(Locale.ROOT, "%.2f", averageFrameTimeMs),
					String.format(Locale.ROOT, "%.2f", p95FrameTimeMs),
					String.format(Locale.ROOT, "%.2f", p99FrameTimeMs),
					String.format(Locale.ROOT, "%.2f", worstFrameTimeMs)
				).withStyle(ChatFormatting.YELLOW),
				Component.translatable(
					"butter.bench.subsystems_avg",
					String.format(Locale.ROOT, "%.3f", avgChunkMs),
					String.format(Locale.ROOT, "%.3f", avgVisibilityMs),
					String.format(Locale.ROOT, "%.3f", avgBlockEntityMs)
				).withStyle(ChatFormatting.AQUA),
				Component.translatable(
					"butter.bench.subsystems_total",
					String.format(Locale.ROOT, "%.1f", totalChunkMs),
					String.format(Locale.ROOT, "%.1f", totalVisibilityMs),
					String.format(Locale.ROOT, "%.1f", totalBlockEntityMs)
				).withStyle(ChatFormatting.GRAY),
				Component.translatable(
					"butter.bench.diag_line_1",
					Long.toString(d.sectionsRenderedByButter()),
					Long.toString(d.regionsDrawn()),
					Long.toString(d.multiDrawBatches()),
					Long.toString(d.vanillaChunkFallbackCount())
				).withStyle(ChatFormatting.WHITE),
				Component.translatable(
					"butter.bench.diag_line_2",
					Long.toString(d.meshedSections()),
					Long.toString(d.fastMeshedSections()),
					Long.toString(d.delegatedCustomSections()),
					Long.toString(d.vanillaCompilerFallbacks()),
					d.mesherFallbackTripped() ? "YES" : "NO",
					Long.toString(d.culledBlockFaces()),
					Long.toString(d.customModelQuads())
				).withStyle(ChatFormatting.GRAY),
				Component.translatable(
					"butter.bench.diag_line_3",
					Long.toString(d.sectionsVisited()),
					Long.toString(d.sectionsCulledByVisGraph())
				).withStyle(ChatFormatting.GRAY),
				Component.translatable(
					"butter.bench.diag_line_4",
					Long.toString(d.translucentSortsScheduled()),
					Long.toString(d.translucentSortsSkippedByTrigger()),
					Long.toString(d.translucentIndexUploads())
				).withStyle(ChatFormatting.GRAY),
				Component.translatable(
					"butter.bench.diag_line_5",
					Long.toString(d.culledBlockEntities()),
					Long.toString(d.culledDistantEntities()),
					Long.toString(d.skippedParticleUpdates()),
					Long.toString(d.debouncedSectionRebuilds())
				).withStyle(ChatFormatting.GRAY),
				Component.translatable(
					"butter.bench.spikes_line",
					Integer.toString(phases != null ? phases.spikeFrames() : 0),
					String.format(Locale.ROOT, "%.1f", phases != null ? phases.spikeThresholdMs() : 0.0),
					phases != null ? phases.dominantSpikePhase() : "-"
				).withStyle(ChatFormatting.LIGHT_PURPLE),
				Component.translatable(
					"butter.bench.occlusion_line",
					Long.toString(phases != null ? phases.entityTicksCulled() : 0L),
					Long.toString(phases != null ? phases.entityRendersCulled() : 0L),
					Long.toString(phases != null ? phases.animateSamplesSkipped() : 0L)
				).withStyle(ChatFormatting.LIGHT_PURPLE),
				Component.translatable("butter.bench.saved_log", reportFileName).withStyle(ChatFormatting.DARK_GRAY)
			);
		}
	}
}
