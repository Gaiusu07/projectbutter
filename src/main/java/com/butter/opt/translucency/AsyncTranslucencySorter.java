package com.butter.opt.translucency;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.ShaderPipelineHints;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.learning.LearnedRuntimeAdjustments;
import com.butter.learning.WorldPatternLearner;
import com.butter.metrics.ButterDiagnostics;
import com.butter.mixin.chunk.RenderSectionAccessor;
import com.butter.opt.pacing.FramePacingBudget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.pipeline.IndexType;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.nio.ByteBuffer;
import java.util.Iterator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coordinates incremental translucent section triggers ({@code NONE},
 * {@code STATIC_NORMAL_RELATIVE} plane crossings, and distance-scaled {@code DYNAMIC} thresholds)
 * paired with zero-allocation worker-thread Radix/Insertion sorting directly into region
 * {@link com.butter.opt.chunk.buffer.VulkanBufferArena} custom index buffers.
 */
public final class AsyncTranslucencySorter {
	private static final int MAX_TRACKED_SECTIONS = 8192;
	private static final double IMMEDIATE_NEAR_DIST_SQ = 24.0 * 24.0;
	private static final double FAR_THRESHOLD_DIST_SQ = 48.0 * 48.0;

	private static final AsyncTranslucencySorter INSTANCE = new AsyncTranslucencySorter();

	private final ConcurrentHashMap<Long, SortRecord> lastSortedBySection = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<Long, TranslucentSectionData> sectionDataByNode = new ConcurrentHashMap<>();
	private final AtomicLong activeFrameNumber = new AtomicLong(-1L);
	private final AtomicInteger scheduledResortsThisFrame = new AtomicInteger(0);

	private final AtomicLong skippedByThreshold = new AtomicLong(0L);
	private final AtomicLong deferredByBudget = new AtomicLong(0L);
	private final AtomicLong completedAsyncSorts = new AtomicLong(0L);
	private final AtomicLong skippedStatic = new AtomicLong(0L);
	private final AtomicLong skippedDynamic = new AtomicLong(0L);
	private final AtomicLong planeTriggers = new AtomicLong(0L);
	private final AtomicLong distanceTriggers = new AtomicLong(0L);
	private final AtomicLong forcedResorts = new AtomicLong(0L);
	private final AtomicInteger activeWorkerSorts = new AtomicInteger(0);
	private final AtomicBoolean fallbackTripped = new AtomicBoolean(false);

	// Per-frame snapshot refreshed once on frame boundary to avoid repeated config/camera lookups.
	private volatile boolean cachedEnabled = true;
	private volatile float cachedYaw = 0.0f;
	private volatile float cachedPitch = 0.0f;
	private volatile double cachedThresholdSq = 0.25;
	private volatile int cachedBaseCap = 8;
	private volatile boolean cachedPacingEnabled = true;
	private volatile Vec3 latestCameraPos = null;

	private AsyncTranslucencySorter() {
	}

	public static AsyncTranslucencySorter getInstance() {
		return INSTANCE;
	}

	public boolean isEnabled() {
		if (fallbackTripped.get()) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled || !config.vulkanChunk.asyncTranslucencySort) {
			return false;
		}
		ShaderPipelineHints hints = ButterVulkanApi.getInstance().getActivePipelineHints();
		return !hints.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.ASYNC_TRANSLUCENCY_SORT);
	}

	/** What {@code LevelRenderer.scheduleResort} should do with a section. */
	public enum ResortDecision {
		/** Butter doesn't know the section: leave the decision to vanilla. */
		VANILLA,
		/** No resort now. */
		SKIP,
		/** Resort now, even where vanilla's per-block check would not have noticed the change. */
		RESORT
	}

	/**
	 * Stores the translucent classification produced on the meshing worker. {@code null} means the
	 * mesh couldn't be read: the section is then sorted from vanilla's own sort state.
	 */
	public void registerSectionData(long sectionNode, TranslucentSectionData data) {
		if (fallbackTripped.get()) {
			return;
		}
		if (data == null) {
			sectionDataByNode.remove(sectionNode);
			return;
		}
		evictSectionDataIfNeeded();
		sectionDataByNode.put(sectionNode, data);
		// A freshly built mesh comes sorted by vanilla (3D distance at build time). Plane-triggered
		// sections stay with their cell unset, so the first check after the build resorts them with
		// Butter's exact order; distance-sorted ones are already right for the build position.
		if (data.sortType() == TranslucentSortType.DYNAMIC) {
			recordSortedPose(sectionNode);
		}
	}

	/** Kept for callers that only need a yes/no: true unless the decision is SKIP. */
	public boolean shouldScheduleResort(long sectionNode, Vec3 cameraPos, boolean forceResort, boolean isNear) {
		return decideResort(sectionNode, cameraPos, forceResort, isNear) != ResortDecision.SKIP;
	}

	/**
	 * Decides whether a translucent section needs resorting now.
	 *
	 * <ul>
	 *   <li>NONE: never.</li>
	 *   <li>STATIC_NORMAL_RELATIVE: only when the camera is in a different plane cell than at the
	 *   last sort, i.e. it crossed the plane of one of the section's faces. Vanilla only looks again
	 *   when the camera enters another block, so a crossing inside a block (the water surface at
	 *   14/16 of a block) is caught only here, and the resort is then started by Butter itself.</li>
	 *   <li>DYNAMIC: after the camera moved the configured distance (doubled for far sections).
	 *   Rotation alone never resorts: back-to-front order by distance doesn't depend on it.</li>
	 * </ul>
	 * A standing camera resorts nothing. Resorts are capped per frame; ones near the camera are
	 * only deferred when the frame is already over budget.
	 */
	public ResortDecision decideResort(long sectionNode, Vec3 cameraPos, boolean forceResort, boolean isNear) {
		if (cameraPos == null || fallbackTripped.get()) {
			return ResortDecision.VANILLA;
		}
		latestCameraPos = cameraPos;
		FramePacingBudget pacing = FramePacingBudget.getInstance();
		syncFrameWindow(pacing.getFrameNumber(), cameraPos);
		if (!cachedEnabled) {
			return ResortDecision.VANILLA;
		}

		ButterDiagnostics diagnostics = ButterDiagnostics.getInstance();
		TranslucentSectionData data = sectionDataByNode.get(sectionNode);
		long newCell = 0L;
		boolean planeTrigger = false;

		if (data != null) {
			TranslucentSortType sortType = data.sortType();
			if (sortType == TranslucentSortType.NONE
				|| (sortType == TranslucentSortType.STATIC_NORMAL_RELATIVE && !data.hasTriggers())) {
				skippedByThreshold.incrementAndGet();
				skippedStatic.incrementAndGet();
				diagnostics.recordTranslucentSortSkippedByTrigger();
				return ResortDecision.SKIP;
			}
			if (sortType == TranslucentSortType.STATIC_NORMAL_RELATIVE) {
				newCell = data.computePlaneCell(cameraPos.x, cameraPos.y, cameraPos.z);
				if (newCell == data.getLastPlaneCell()) {
					skippedByThreshold.incrementAndGet();
					skippedStatic.incrementAndGet();
					diagnostics.recordTranslucentSortSkippedByTrigger();
					return ResortDecision.SKIP;
				}
				planeTrigger = true;
			}
		}

		if (!planeTrigger) {
			double distToSecSq = distanceSqToSection(sectionNode, cameraPos);
			double effThresholdSq = distToSecSq > FAR_THRESHOLD_DIST_SQ ? cachedThresholdSq * 4.0 : cachedThresholdSq;
			SortRecord prev = lastSortedBySection.get(sectionNode);
			if (prev != null) {
				double dx = cameraPos.x - prev.camX();
				double dy = cameraPos.y - prev.camY();
				double dz = cameraPos.z - prev.camZ();
				if (dx * dx + dy * dy + dz * dz < effThresholdSq) {
					skippedByThreshold.incrementAndGet();
					skippedDynamic.incrementAndGet();
					diagnostics.recordTranslucentSortSkippedByTrigger();
					return ResortDecision.SKIP;
				}
			}
		}

		int baseCap = cachedBaseCap;
		int effectiveCap = baseCap;
		boolean immediateNear = isNear || distanceSqToSection(sectionNode, cameraPos) <= IMMEDIATE_NEAR_DIST_SQ;
		if (cachedPacingEnabled) {
			if (pacing.isMeshUploadBudgetExceeded() || pacing.isOverFrameBudget()) {
				if (!immediateNear) {
					deferredByBudget.incrementAndGet();
					return ResortDecision.SKIP;
				}
				effectiveCap = 1;
			} else if (pacing.getElapsedFrameNanos() > pacing.getChunkBudgetNanos()) {
				effectiveCap = Math.max(1, baseCap / 2);
			}
		}
		while (true) {
			int current = scheduledResortsThisFrame.get();
			if (current >= effectiveCap) {
				deferredByBudget.incrementAndGet();
				return ResortDecision.SKIP;
			}
			if (scheduledResortsThisFrame.compareAndSet(current, current + 1)) {
				break;
			}
		}
		recordSortedPose(sectionNode);
		if (planeTrigger) {
			data.setLastPlaneCell(newCell);
			planeTriggers.incrementAndGet();
		} else {
			distanceTriggers.incrementAndGet();
		}
		diagnostics.recordTranslucentSortScheduled();
		return data != null ? ResortDecision.RESORT : ResortDecision.VANILLA;
	}

	/** Counts a resort Butter started where vanilla's per-block check saw no change. */
	public void noteForcedResort() {
		forcedResorts.incrementAndGet();
	}

	/**
	 * Executes translucent quad sorting entirely on a worker thread using primitive
	 * Insertion/Radix sort and uploads ONLY the updated index buffer directly into MC 26.3's
	 * native {@code SectionUberBuffers} without rebuilding vertices or double staging.
	 *
	 * @return {@code true} if Butter handled the task (caller should skip vanilla sorting)
	 */
	public boolean executeWorkerResort(SectionRenderDispatcher.RenderSection section, CompiledSectionMesh compiledMesh) {
		if (!isEnabled() || section == null || compiledMesh == null) {
			return false;
		}
		long sectionNode = section.getSectionNode();
		try {
			Vec3 cam = latestCameraPos;
			if (cam == null) {
				Camera c = getMainCameraSafe();
				cam = c != null ? c.position() : null;
			}
			if (cam == null) {
				return false;
			}

			TranslucentSectionData data = sectionDataByNode.get(sectionNode);
			float[] centroids;
			int quadCount;
			IndexType indexType;

			if (data != null) {
				if (data.sortType() == TranslucentSortType.NONE
					|| (data.sortType() == TranslucentSortType.STATIC_NORMAL_RELATIVE && !data.hasTriggers())) {
					compiledMesh.setTranslucencyPointOfView(TranslucencyPointOfView.of(cam, sectionNode));
					return true;
				}
				centroids = data.centroids();
				quadCount = data.quadCount();
				indexType = data.indexType();
			} else {
				MeshData.SortState state = compiledMesh.getTransparencyState();
				if (state == null || state.centroids() == null || state.centroids().size() <= 0) {
					compiledMesh.setTranslucencyPointOfView(TranslucencyPointOfView.of(cam, sectionNode));
					return true;
				}
				centroids = TranslucentQuadSorter.extractCentroids(state.centroids());
				quadCount = state.centroids().size();
				indexType = state.indexType();
			}

			if (centroids == null || quadCount <= 0) {
				return false;
			}

			float localCamX = (float) (cam.x - SectionPos.sectionToBlockCoord(SectionPos.x(sectionNode)));
			float localCamY = (float) (cam.y - SectionPos.sectionToBlockCoord(SectionPos.y(sectionNode)));
			float localCamZ = (float) (cam.z - SectionPos.sectionToBlockCoord(SectionPos.z(sectionNode)));

			ByteBuffer sortedIndexBuf = data != null
				? TranslucentQuadSorter.sortSection(data, localCamX, localCamY, localCamZ)
				: TranslucentQuadSorter.sortToDirectBuffer(centroids, quadCount, indexType, localCamX, localCamY, localCamZ);
			if (sortedIndexBuf == null || !sortedIndexBuf.hasRemaining()) {
				return false;
			}

			if (!(section instanceof RenderSectionAccessor accessor)) {
				return false;
			}

			boolean uploaded = false;
			int spins = 0;
			while (!(uploaded = accessor.butter$addSectionBuffersToUberBuffer(
				ChunkSectionLayer.TRANSLUCENT,
				compiledMesh,
				null,
				sortedIndexBuf
			))) {
				if (RenderSystem.isOnRenderThread() || spins >= 256) {
					break;
				}
				Thread.onSpinWait();
				spins++;
			}
			if (!uploaded) {
				return false;
			}

			compiledMesh.setTranslucencyPointOfView(TranslucencyPointOfView.of(cam, sectionNode));
			if (data != null && data.sortType() == TranslucentSortType.STATIC_NORMAL_RELATIVE) {
				data.setLastPlaneCell(data.computePlaneCell(cam.x, cam.y, cam.z));
			}
			return true;
		} catch (Throwable t) {
			tripFallback("executeWorkerResort", t);
			return false;
		}
	}

	/**
	 * Marks entry into a worker-thread {@code ResortTransparencyTask}.
	 */
	public void onAsyncSortBegin() {
		activeWorkerSorts.incrementAndGet();
	}

	/**
	 * Marks completion of a worker-thread {@code ResortTransparencyTask} and records
	 * the sorted camera pose on success.
	 */
	public void onAsyncSortComplete(long sectionNode, boolean succeeded) {
		try {
			if (succeeded) {
				completedAsyncSorts.incrementAndGet();
				recordSortedPose(sectionNode);
			}
		} finally {
			int remaining = activeWorkerSorts.decrementAndGet();
			if (remaining < 0) {
				activeWorkerSorts.compareAndSet(remaining, 0);
			}
		}
	}

	/**
	 * Records a translucent index buffer upload so subsequent frames know the exact camera
	 * pose currently reflected by the GPU index buffer.
	 */
	public void onTranslucentIndexBufferUploaded(long sectionNode) {
		if (!isEnabled()) {
			return;
		}
		recordSortedPose(sectionNode);
	}

	public void invalidateSection(long sectionNode) {
		lastSortedBySection.remove(sectionNode);
		sectionDataByNode.remove(sectionNode);
	}

	public void reset() {
		lastSortedBySection.clear();
		sectionDataByNode.clear();
		latestCameraPos = null;
		activeFrameNumber.set(-1L);
		scheduledResortsThisFrame.set(0);
		activeWorkerSorts.set(0);
		fallbackTripped.set(false);
	}

	public void tripFallback(String context, Throwable t) {
		if (fallbackTripped.compareAndSet(false, true)) {
			ButterClientMod.LOGGER.warn(
				"[Butter] AsyncTranslucencySorter fallback activated in {} ({}); reverting to vanilla sorting.",
				context,
				t != null ? t.getClass().getSimpleName() : "unknown",
				t
			);
		}
	}

	public long getSkippedByThreshold() {
		return skippedByThreshold.get();
	}

	public long getDeferredByBudget() {
		return deferredByBudget.get();
	}

	public long getCompletedAsyncSorts() {
		return completedAsyncSorts.get();
	}

	public int getActiveWorkerSorts() {
		return activeWorkerSorts.get();
	}

	/** Cumulative counters for {@code /butter bench}; subtract two snapshots for a window. */
	public record Stats(
		long planeTriggers,
		long distanceTriggers,
		long forcedResorts,
		long skippedStatic,
		long skippedDynamic,
		long deferred,
		long completed,
		long insertionSorts,
		long radixSorts,
		long axisSorts,
		long topoSorts,
		long topoCycles,
		long sortedQuads,
		long sortNanos
	) {
		public Stats minus(Stats o) {
			return new Stats(
				planeTriggers - o.planeTriggers, distanceTriggers - o.distanceTriggers, forcedResorts - o.forcedResorts,
				skippedStatic - o.skippedStatic, skippedDynamic - o.skippedDynamic, deferred - o.deferred,
				completed - o.completed, insertionSorts - o.insertionSorts, radixSorts - o.radixSorts,
				axisSorts - o.axisSorts, topoSorts - o.topoSorts, topoCycles - o.topoCycles,
				sortedQuads - o.sortedQuads, sortNanos - o.sortNanos
			);
		}
	}

	public Stats stats() {
		return new Stats(
			planeTriggers.get(), distanceTriggers.get(), forcedResorts.get(),
			skippedStatic.get(), skippedDynamic.get(), deferredByBudget.get(), completedAsyncSorts.get(),
			TranslucentQuadSorter.INSERTION_SORTS.sum(), TranslucentQuadSorter.RADIX_SORTS.sum(),
			TranslucentQuadSorter.AXIS_SORTS.sum(), TranslucentQuadSorter.TOPO_SORTS.sum(),
			TranslucentQuadSorter.TOPO_CYCLE_FALLBACKS.sum(), TranslucentQuadSorter.SORTED_QUADS.sum(),
			TranslucentQuadSorter.SORT_NANOS.sum()
		);
	}

	/** Tracked sections per class: {NONE, STATIC_NORMAL_RELATIVE, DYNAMIC, of which topo-sorted}. */
	public int[] classCounts() {
		int[] out = new int[4];
		for (TranslucentSectionData d : sectionDataByNode.values()) {
			out[d.sortType().ordinal()]++;
			if (d.usesTopoSort()) {
				out[3]++;
			}
		}
		return out;
	}

	public int getTrackedSectionCount() {
		return sectionDataByNode.size();
	}

	private void recordSortedPose(long sectionNode) {
		Camera camera = getMainCameraSafe();
		Vec3 pos = camera != null ? camera.position() : latestCameraPos;
		if (pos == null) {
			return;
		}
		evictSortedRecordsIfNeeded();
		float yaw = camera != null ? camera.yRot() : cachedYaw;
		float pitch = camera != null ? camera.xRot() : cachedPitch;
		lastSortedBySection.put(
			sectionNode,
			new SortRecord(
				pos.x,
				pos.y,
				pos.z,
				yaw,
				pitch,
				FramePacingBudget.getInstance().getFrameNumber()
			)
		);
	}

	private void syncFrameWindow(long currentFrame, Vec3 cameraPos) {
		long seen = activeFrameNumber.get();
		if (seen != currentFrame && activeFrameNumber.compareAndSet(seen, currentFrame)) {
			scheduledResortsThisFrame.set(0);
			boolean enabled = isEnabled();
			cachedEnabled = enabled;
			if (!enabled) {
				return;
			}
			ButterConfig config = ButterConfigManager.get();
			LearnedRuntimeAdjustments adjustments = WorldPatternLearner.getInstance().getActiveAdjustments();
			Camera camera = getMainCameraSafe();
			cachedYaw = camera != null ? camera.yRot() : 0.0f;
			cachedPitch = camera != null ? camera.xRot() : 0.0f;
			if (cameraPos != null) {
				latestCameraPos = cameraPos;
			} else if (camera != null && camera.position() != null) {
				latestCameraPos = camera.position();
			}
			double threshold = Math.max(0.1, adjustments.resolveTranslucencySortThreshold(config.vulkanChunk.translucencySortThreshold));
			cachedThresholdSq = threshold * threshold;
			cachedBaseCap = Math.max(2, adjustments.resolveMaxChunkUploadsPerFrame(config.vulkanChunk.maxChunkUploadsPerFrame));
			cachedPacingEnabled = FramePacingBudget.getInstance().isEnabled();
		}
	}

	private void evictSortedRecordsIfNeeded() {
		if (lastSortedBySection.size() < MAX_TRACKED_SECTIONS) {
			return;
		}
		Iterator<Long> it = lastSortedBySection.keySet().iterator();
		int removed = 0;
		while (it.hasNext() && removed < 512) {
			it.next();
			it.remove();
			removed++;
		}
	}

	private void evictSectionDataIfNeeded() {
		if (sectionDataByNode.size() < MAX_TRACKED_SECTIONS) {
			return;
		}
		Iterator<Long> it = sectionDataByNode.keySet().iterator();
		int removed = 0;
		while (it.hasNext() && removed < 512) {
			it.next();
			it.remove();
			removed++;
		}
	}

	private static double distanceSqToSection(long sectionNode, Vec3 cameraPos) {
		double cx = SectionPos.sectionToBlockCoord(SectionPos.x(sectionNode)) + 8.0;
		double cy = SectionPos.sectionToBlockCoord(SectionPos.y(sectionNode)) + 8.0;
		double cz = SectionPos.sectionToBlockCoord(SectionPos.z(sectionNode)) + 8.0;
		double dx = cameraPos.x - cx;
		double dy = cameraPos.y - cy;
		double dz = cameraPos.z - cz;
		return dx * dx + dy * dy + dz * dz;
	}

	private static Camera getMainCameraSafe() {
		try {
			Minecraft mc = Minecraft.getInstance();
			if (mc == null || mc.gameRenderer == null) {
				return null;
			}
			return mc.gameRenderer.mainCamera();
		} catch (Throwable ignored) {
			return null;
		}
	}

	private record SortRecord(
		double camX,
		double camY,
		double camZ,
		float yaw,
		float pitch,
		long sortedFrame
	) {
	}
}
