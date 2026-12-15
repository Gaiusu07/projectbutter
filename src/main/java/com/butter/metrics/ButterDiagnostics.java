package com.butter.metrics;

import com.butter.opt.chunk.BelowFeetSelectiveMesher;
import com.butter.opt.chunk.CompactTerrainVertexWriter;
import com.butter.opt.chunk.ConnectedFaceOcclusionCuller;
import com.butter.opt.chunk.PrimitiveCubeAoMesher;
import com.butter.opt.chunk.buffer.RegionBufferPool;
import com.butter.opt.chunk.mesh.ButterTerrainMesher;
import com.butter.opt.chunk.region.TerrainRenderRegionManager;
import com.butter.opt.translucency.AsyncTranslucencySorter;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Lock-free runtime diagnostic counters proving measurable CPU/GPU work avoided or executed
 * by each Butter subsystem across 15-second {@code /butter bench} windows.
 */
public final class ButterDiagnostics {
	private static final ButterDiagnostics INSTANCE = new ButterDiagnostics();

	private final AtomicLong sectionsCompiled = new AtomicLong(0L);
	private final AtomicLong sectionsCulledByVisGraph = new AtomicLong(0L);
	private final AtomicLong emptySectionsPruned = new AtomicLong(0L);
	private final AtomicLong contiguousBlockStateHits = new AtomicLong(0L);
	private final AtomicLong fallbacksTriggered = new AtomicLong(0L);
	private final AtomicLong visGraphFastPathHits = new AtomicLong(0L);
	private final AtomicLong regionFastPathHits = new AtomicLong(0L);
	private final AtomicLong undergroundOutdoorCulled = new AtomicLong(0L);
	private final AtomicLong hotPathNanos = new AtomicLong(0L);
	private final AtomicLong regionsDrawn = new AtomicLong(0L);
	private final AtomicLong multiDrawBatches = new AtomicLong(0L);
	private final AtomicLong sectionsRenderedByButter = new AtomicLong(0L);
	private final AtomicLong vanillaChunkFallbackCount = new AtomicLong(0L);
	private final AtomicLong meshedSections = new AtomicLong(0L);
	private final AtomicLong culledBlockFaces = new AtomicLong(0L);
	private final AtomicLong compactVerticesWritten = new AtomicLong(0L);
	private final AtomicLong customModelQuads = new AtomicLong(0L);
	private final AtomicLong sectionsVisited = new AtomicLong(0L);
	private final AtomicLong sectionsCulledBelowFeet = new AtomicLong(0L);
	private final AtomicLong visibilityCacheHits = new AtomicLong(0L);
	private final AtomicLong translucentSortsScheduled = new AtomicLong(0L);
	private final AtomicLong translucentSortsSkippedByTrigger = new AtomicLong(0L);
	private final AtomicLong translucentIndexUploads = new AtomicLong(0L);
	private final AtomicLong culledBlockEntities = new AtomicLong(0L);
	private final AtomicLong throttledEntities = new AtomicLong(0L);
	private final AtomicLong skippedParticleUpdates = new AtomicLong(0L);
	private final AtomicLong skippedAnimatedSprites = new AtomicLong(0L);
	private final AtomicLong debouncedSectionRebuilds = new AtomicLong(0L);
	private final AtomicLong vanillaCompilerFallbacks = new AtomicLong(0L);
	private final AtomicLong fastMeshedSections = new AtomicLong(0L);
	private final AtomicLong delegatedCustomSections = new AtomicLong(0L);

	private ButterDiagnostics() {
	}

	public static ButterDiagnostics getInstance() {
		return INSTANCE;
	}

	public void recordSectionCompiled() {
		sectionsCompiled.incrementAndGet();
	}

	public void recordMesherStats(long culledFaces, long customQuads) {
		recordMesherStats(culledFaces, customQuads, true, customQuads > 0L);
	}

	public void recordMesherStats(
		long culledFaces,
		long customQuads,
		boolean usedFastPath,
		boolean usedDelegateCustom
	) {
		meshedSections.incrementAndGet();
		if (usedFastPath) {
			fastMeshedSections.incrementAndGet();
		}
		if (usedDelegateCustom) {
			delegatedCustomSections.incrementAndGet();
		}
		if (culledFaces > 0L) {
			culledBlockFaces.addAndGet(culledFaces);
		}
		if (customQuads > 0L) {
			customModelQuads.addAndGet(customQuads);
		}
	}

	public void recordCompactVerticesWritten(long count) {
		if (count > 0L) {
			compactVerticesWritten.addAndGet(count);
		}
	}

	public void recordSectionsCulledByVisGraph(long count) {
		if (count > 0L) {
			sectionsCulledByVisGraph.addAndGet(count);
		}
	}

	public void recordSectionsVisited(int count) {
		if (count > 0) {
			sectionsVisited.addAndGet(count);
		}
	}

	public void recordSectionsCulledBelowFeet(int count) {
		if (count > 0) {
			sectionsCulledBelowFeet.addAndGet(count);
		}
	}

	public void recordVisibilityCacheHit() {
		visibilityCacheHits.incrementAndGet();
	}

	public void recordEmptySectionsPruned(long count) {
		if (count > 0L) {
			emptySectionsPruned.addAndGet(count);
		}
	}

	public void recordContiguousBlockStateHit() {
		contiguousBlockStateHits.incrementAndGet();
	}

	public void recordContiguousBlockStateHits(long count) {
		if (count > 0L) {
			contiguousBlockStateHits.addAndGet(count);
		}
	}

	public void recordVisGraphFastPathHit() {
		visGraphFastPathHits.incrementAndGet();
	}

	public void recordRegionFastPathHit() {
		regionFastPathHits.incrementAndGet();
	}

	public void recordUndergroundOutdoorCulled(long count) {
		if (count > 0L) {
			undergroundOutdoorCulled.addAndGet(count);
		}
	}

	public void recordHotPathNanos(long nanos) {
		if (nanos > 0L) {
			hotPathNanos.addAndGet(nanos);
		}
	}

	public void recordButterTerrainDispatch(long regions, long batches, long sections) {
		if (regions > 0L) {
			regionsDrawn.addAndGet(regions);
		}
		if (batches > 0L) {
			multiDrawBatches.addAndGet(batches);
		}
		if (sections > 0L) {
			sectionsRenderedByButter.addAndGet(sections);
		}
	}

	public void recordVanillaChunkFallback() {
		vanillaChunkFallbackCount.incrementAndGet();
	}

	public void recordFallback() {
		fallbacksTriggered.incrementAndGet();
	}

	public void recordTranslucentSortScheduled() {
		translucentSortsScheduled.incrementAndGet();
	}

	public void recordTranslucentSortSkippedByTrigger() {
		translucentSortsSkippedByTrigger.incrementAndGet();
	}

	public void recordTranslucentIndexUpload() {
		translucentIndexUploads.incrementAndGet();
	}

	public void recordCulledBlockEntity() {
		culledBlockEntities.incrementAndGet();
	}

	public void recordThrottledEntity() {
		throttledEntities.incrementAndGet();
	}

	public void recordSkippedParticleUpdate() {
		skippedParticleUpdates.incrementAndGet();
	}

	public void recordSkippedAnimatedSprite() {
		skippedAnimatedSprites.incrementAndGet();
	}

	public void recordDebouncedSectionRebuild() {
		debouncedSectionRebuilds.incrementAndGet();
	}

	public void recordVanillaCompilerFallback() {
		vanillaCompilerFallbacks.incrementAndGet();
	}

	public Snapshot captureSnapshot() {
		return new Snapshot(
			sectionsCompiled.get(),
			sectionsCulledByVisGraph.get(),
			emptySectionsPruned.get(),
			contiguousBlockStateHits.get(),
			fallbacksTriggered.get(),
			BelowFeetSelectiveMesher.getInstance().getTotalSkippedBlocks(),
			ConnectedFaceOcclusionCuller.getInstance().getTotalOmittedFaces(),
			PrimitiveCubeAoMesher.getInstance().getTotalCacheHits(),
			AsyncTranslucencySorter.getInstance().getSkippedByThreshold(),
			AsyncTranslucencySorter.getInstance().getDeferredByBudget(),
			TerrainRenderRegionManager.getInstance().getTotalRegionGroupedFrames(),
			RegionBufferPool.getInstance().getActiveSegmentCount(),
			RegionBufferPool.getInstance().getTotalReusedAllocations(),
			RegionBufferPool.getInstance().getAllocatedKilobytes(),
			visGraphFastPathHits.get(),
			regionFastPathHits.get(),
			undergroundOutdoorCulled.get(),
			hotPathNanos.get(),
			regionsDrawn.get(),
			multiDrawBatches.get(),
			sectionsRenderedByButter.get(),
			vanillaChunkFallbackCount.get(),
			meshedSections.get(),
			culledBlockFaces.get(),
			Math.max(compactVerticesWritten.get(), CompactTerrainVertexWriter.getInstance().getTotalCompactVerticesWritten()),
			customModelQuads.get(),
			sectionsVisited.get(),
			sectionsCulledBelowFeet.get(),
			visibilityCacheHits.get(),
			translucentSortsScheduled.get(),
			translucentSortsSkippedByTrigger.get(),
			translucentIndexUploads.get(),
			culledBlockEntities.get(),
			throttledEntities.get(),
			skippedParticleUpdates.get(),
			skippedAnimatedSprites.get(),
			debouncedSectionRebuilds.get(),
			vanillaCompilerFallbacks.get(),
			fastMeshedSections.get(),
			delegatedCustomSections.get(),
			ButterTerrainMesher.getInstance().isFallbackTripped()
		);
	}

	public record Snapshot(
		long sectionsCompiled,
		long sectionsCulledByVisGraph,
		long emptySectionsPruned,
		long contiguousBlockStateHits,
		long fallbacksTriggered,
		long belowFeetSkippedBlocks,
		long omittedFaces,
		long aoCacheHits,
		long translucentSortsSkipped,
		long translucentSortsDeferred,
		long regionGroupedFrames,
		int arenaActiveSegments,
		long arenaReusedAllocations,
		int arenaAllocatedKb,
		long visGraphFastPathHits,
		long regionFastPathHits,
		long undergroundOutdoorCulled,
		long hotPathNanos,
		long regionsDrawn,
		long multiDrawBatches,
		long sectionsRenderedByButter,
		long vanillaChunkFallbackCount,
		long meshedSections,
		long culledBlockFaces,
		long compactVerticesWritten,
		long customModelQuads,
		long sectionsVisited,
		long sectionsCulledBelowFeet,
		long visibilityCacheHits,
		long translucentSortsScheduled,
		long translucentSortsSkippedByTrigger,
		long translucentIndexUploads,
		long culledBlockEntities,
		long throttledEntities,
		long skippedParticleUpdates,
		long skippedAnimatedSprites,
		long debouncedSectionRebuilds,
		long vanillaCompilerFallbacks,
		long fastMeshedSections,
		long delegatedCustomSections,
		boolean mesherFallbackTripped
	) {
		public Delta deltaSince(Snapshot start) {
			if (start == null) {
				return Delta.EMPTY;
			}
			return new Delta(
				Math.max(0L, sectionsCompiled - start.sectionsCompiled),
				Math.max(0L, sectionsCulledByVisGraph - start.sectionsCulledByVisGraph),
				Math.max(0L, emptySectionsPruned - start.emptySectionsPruned),
				Math.max(0L, contiguousBlockStateHits - start.contiguousBlockStateHits),
				Math.max(0L, fallbacksTriggered - start.fallbacksTriggered),
				Math.max(0L, belowFeetSkippedBlocks - start.belowFeetSkippedBlocks),
				Math.max(0L, omittedFaces - start.omittedFaces),
				Math.max(0L, aoCacheHits - start.aoCacheHits),
				Math.max(0L, translucentSortsSkipped - start.translucentSortsSkipped),
				Math.max(0L, translucentSortsDeferred - start.translucentSortsDeferred),
				Math.max(0L, regionGroupedFrames - start.regionGroupedFrames),
				arenaActiveSegments,
				Math.max(0L, arenaReusedAllocations - start.arenaReusedAllocations),
				arenaAllocatedKb,
				Math.max(0L, visGraphFastPathHits - start.visGraphFastPathHits),
				Math.max(0L, regionFastPathHits - start.regionFastPathHits),
				Math.max(0L, undergroundOutdoorCulled - start.undergroundOutdoorCulled),
				Math.max(0L, hotPathNanos - start.hotPathNanos),
				Math.max(0L, regionsDrawn - start.regionsDrawn),
				Math.max(0L, multiDrawBatches - start.multiDrawBatches),
				Math.max(0L, sectionsRenderedByButter - start.sectionsRenderedByButter),
				Math.max(0L, vanillaChunkFallbackCount - start.vanillaChunkFallbackCount),
				Math.max(0L, meshedSections - start.meshedSections),
				Math.max(0L, culledBlockFaces - start.culledBlockFaces),
				Math.max(0L, compactVerticesWritten - start.compactVerticesWritten),
				Math.max(0L, customModelQuads - start.customModelQuads),
				Math.max(0L, sectionsVisited - start.sectionsVisited),
				Math.max(0L, sectionsCulledBelowFeet - start.sectionsCulledBelowFeet),
				Math.max(0L, visibilityCacheHits - start.visibilityCacheHits),
				Math.max(0L, translucentSortsScheduled - start.translucentSortsScheduled),
				Math.max(0L, translucentSortsSkippedByTrigger - start.translucentSortsSkippedByTrigger),
				Math.max(0L, translucentIndexUploads - start.translucentIndexUploads),
				Math.max(0L, culledBlockEntities - start.culledBlockEntities),
				Math.max(0L, throttledEntities - start.throttledEntities),
				Math.max(0L, skippedParticleUpdates - start.skippedParticleUpdates),
				Math.max(0L, skippedAnimatedSprites - start.skippedAnimatedSprites),
				Math.max(0L, debouncedSectionRebuilds - start.debouncedSectionRebuilds),
				Math.max(0L, vanillaCompilerFallbacks - start.vanillaCompilerFallbacks),
				Math.max(0L, fastMeshedSections - start.fastMeshedSections),
				Math.max(0L, delegatedCustomSections - start.delegatedCustomSections),
				mesherFallbackTripped
			);
		}
	}

	public record Delta(
		long sectionsCompiled,
		long sectionsCulledByVisGraph,
		long emptySectionsPruned,
		long contiguousBlockStateHits,
		long fallbacksTriggered,
		long belowFeetSkippedBlocks,
		long omittedFaces,
		long aoCacheHits,
		long translucentSortsSkipped,
		long translucentSortsDeferred,
		long regionGroupedFrames,
		int arenaActiveSegments,
		long arenaReusedAllocations,
		int arenaAllocatedKb,
		long visGraphFastPathHits,
		long regionFastPathHits,
		long undergroundOutdoorCulled,
		long hotPathNanos,
		long regionsDrawn,
		long multiDrawBatches,
		long sectionsRenderedByButter,
		long vanillaChunkFallbackCount,
		long meshedSections,
		long culledBlockFaces,
		long compactVerticesWritten,
		long customModelQuads,
		long sectionsVisited,
		long sectionsCulledBelowFeet,
		long visibilityCacheHits,
		long translucentSortsScheduled,
		long translucentSortsSkippedByTrigger,
		long translucentIndexUploads,
		long culledBlockEntities,
		long throttledEntities,
		long skippedParticleUpdates,
		long skippedAnimatedSprites,
		long debouncedSectionRebuilds,
		long vanillaCompilerFallbacks,
		long fastMeshedSections,
		long delegatedCustomSections,
		boolean mesherFallbackTripped
	) {
		public static final Delta EMPTY = new Delta(
			0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0, 0L, 0, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, false
		);
	}
}
