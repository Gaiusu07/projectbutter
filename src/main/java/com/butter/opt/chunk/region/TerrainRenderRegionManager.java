package com.butter.opt.chunk.region;

import com.butter.opt.chunk.mesh.QuadFacingSorter;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.RenderPhase;
import com.butter.api.vulkan.ShaderPipelineHints;
import com.butter.api.vulkan.VulkanFrameContext;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.metrics.ButterDiagnostics;
import com.butter.metrics.ButterMetrics;
import com.butter.opt.chunk.VulkanChunkUploadCoalescer;
import com.butter.opt.chunk.buffer.RegionBufferPool;
import com.butter.opt.chunk.buffer.SharedQuadIndexBuffer;
import com.butter.opt.chunk.buffer.VulkanBufferArena;
import com.butter.opt.modpack.ModCompatDetector;
import com.butter.opt.pacing.FramePacingBudget;
import com.butter.opt.quality.SmartTextureAnimationController;
import com.butter.opt.visibility.VisibilityContextMode;
import com.butter.opt.visibility.VisibilityContextTracker;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DynamicGpuData;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Owns spatial {@link RenderRegion}s (8x4x8 subchunks) and executes Butter's direct GPU
 * multi-draw indirect terrain preparation and rendering loop over Vulkan without per-frame
 * heap allocations, replacing vanilla chunk dispatch while keeping safe fallback and
 * {@link ButterVulkanApi} render-phase callbacks intact.
 */
public final class TerrainRenderRegionManager {
	private static final int LAYER_COUNT = ChunkSectionLayer.values().length;
	private static final int CHUNK_INFO_BYTES = DynamicGpuData.CHUNK_SECTION_UBO_SIZE; // 16 bytes
	private static final int INDIRECT_CMD_BYTES = RenderPass.INDIRECT_INDEXED_DRAW_SIZE; // 20 bytes
	private static final int INITIAL_REGION_SLOTS = 256;
	private static final int INITIAL_BATCH_SLOTS = 128;

	private static final TerrainRenderRegionManager INSTANCE = new TerrainRenderRegionManager();

	private final EnumMap<ChunkSectionLayer, List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>> emptyDrawGroups;
	private final Long2ObjectOpenHashMap<RenderRegion> regions = new Long2ObjectOpenHashMap<>(INITIAL_REGION_SLOTS);
	private final Object regionMapLock = new Object();
	private final AtomicBoolean fallbackTripped = new AtomicBoolean(false);

	private final AtomicInteger lastActiveRegionCount = new AtomicInteger(0);
	private final AtomicInteger lastGroupedSectionCount = new AtomicInteger(0);
	private final AtomicBoolean lastUsedIndirectMultiDraw = new AtomicBoolean(true);
	private final AtomicLong totalRegionGroupedFrames = new AtomicLong(0L);
	private final AtomicInteger phaseFrameCounter = new AtomicInteger(0);
	private final AtomicLong uploadEpoch = new AtomicLong(0L);

	// Pre-allocated render-thread flat structures for zero per-frame allocation.
	private RenderRegion[] activeRegions = new RenderRegion[INITIAL_REGION_SLOTS];
	private int activeRegionCount = 0;
	private long[] activeAnimatedSections = new long[128];
	private int activeAnimatedSectionCount = 0;

	private ByteBuffer infoStagingBuf = ByteBuffer.allocateDirect(INITIAL_REGION_SLOTS * 16 * CHUNK_INFO_BYTES)
		.order(ByteOrder.LITTLE_ENDIAN);
	private ByteBuffer cmdStagingBuf = ByteBuffer.allocateDirect(INITIAL_REGION_SLOTS * 24 * INDIRECT_CMD_BYTES)
		.order(ByteOrder.LITTLE_ENDIAN);

	private final BatchSlot[][] layerBatches = new BatchSlot[LAYER_COUNT][];
	private final int[] layerBatchCounts = new int[LAYER_COUNT];

	private RegionBufferPool.FrameUploadSlices preparedSlices;
	private volatile boolean framePreparedForDispatch = false;
	private int preparedSectionInfoCount = 0;
	private int preparedCmdCount = 0;
	private boolean lastPreparedReverseTranslucent = false;
	private boolean lastBuildHadFading = true;
	private long lastPreparedUploadEpoch = -1L;
	private int lastPreparedInputSize = -1;
	private long lastPreparedSectionHash = 0L;
	/** Camera block position used for per-direction face culling; part of the command reuse key. */
	private int camBlockX;
	private int camBlockY;
	private int camBlockZ;
	private boolean facingCullActive;
	private long lastPreparedCameraKey = Long.MIN_VALUE;
	private long lastPreparedOcclusionVersion = Long.MIN_VALUE;
	private long lastPreparedFogKey = Long.MIN_VALUE;
	private final java.util.concurrent.atomic.AtomicLong facingQuadsCulled = new java.util.concurrent.atomic.AtomicLong();
	private final java.util.concurrent.atomic.AtomicLong facingQuadsDrawn = new java.util.concurrent.atomic.AtomicLong();
	// What the prepared commands hold, per layer, so every drawn frame can be counted (TerrainGpuStats).
	private final int[] preparedLayerCmds = new int[LAYER_COUNT];
	private final int[] preparedLayerSectionLayers = new int[LAYER_COUNT];
	private final long[] preparedLayerQuadsDrawn = new long[LAYER_COUNT];
	private final long[] preparedLayerQuadsSkipped = new long[LAYER_COUNT];
	private int curSectionLayers;
	private long curQuadsDrawn;
	private long curQuadsSkipped;
	private long lastStatsFrame = Long.MIN_VALUE;
	/** The empty vanilla {@link ChunkSectionsToRender} handed back for the frame Butter draws itself. */
	private ChunkSectionsToRender activeSentinel = null;
	private volatile boolean ownsUploads = false;

	private TerrainRenderRegionManager() {
		this.emptyDrawGroups = new EnumMap<>(ChunkSectionLayer.class);
		for (ChunkSectionLayer layer : ChunkSectionLayer.values()) {
			this.emptyDrawGroups.put(layer, Collections.emptyList());
		}
		for (int l = 0; l < LAYER_COUNT; l++) {
			layerBatches[l] = new BatchSlot[INITIAL_BATCH_SLOTS];
			for (int b = 0; b < INITIAL_BATCH_SLOTS; b++) {
				layerBatches[l][b] = new BatchSlot();
			}
		}
		ButterConfigManager.addListener(config -> {
			fallbackTripped.set(false);
			invalidatePreparedCache();
		});
	}

	public static TerrainRenderRegionManager getInstance() {
		return INSTANCE;
	}

	/**
	 * Whether Butter currently owns terrain geometry. While true, compiled sections are uploaded
	 * only into Butter's region arenas (vanilla's uber-buffers receive nothing, so there is one
	 * copy in VRAM) and Butter draws all terrain.
	 */
	public boolean ownsTerrainUploads() {
		return ownsUploads;
	}

	/**
	 * Re-evaluates ownership once per prepare call on the render thread. On a change, the old
	 * owner's data is useless to the new one, so Butter's pending and uploaded geometry is dropped
	 * and every section is rebuilt; the new owner receives all of them.
	 *
	 * @param indirectPath whether vanilla is on its indirect terrain path this frame (the only path
	 *                     Butter replaces)
	 */
	public void syncOwnership(boolean indirectPath) {
		boolean desired = indirectPath && isEnabled() && !VulkanChunkUploadCoalescer.getInstance().isTripped();
		if (desired) {
			ShaderPipelineHints hints = ButterVulkanApi.getInstance().getActivePipelineHints();
			// A shader backend that renders its own shadow pass needs vanilla's buffers there.
			desired = !hints.requiresShadowPass();
		}
		boolean wantCompact = desired && com.butter.opt.chunk.vertex.CompactTerrainCodec.isWanted();
		boolean compactChanged = wantCompact != com.butter.opt.chunk.vertex.CompactTerrainCodec.isActive();
		if (desired == ownsUploads && !compactChanged) {
			return;
		}
		if (desired != ownsUploads) {
			ButterClientMod.LOGGER.info("[Butter] Terrain uploads now owned by {}; rebuilding all sections.", desired ? "Butter" : "vanilla");
		}
		if (compactChanged) {
			ButterClientMod.LOGGER.info("[Butter] Terrain vertices now {} bytes; rebuilding all sections.",
				wantCompact ? com.butter.opt.chunk.vertex.CompactTerrainCodec.STRIDE : 28);
		}
		ownsUploads = desired;
		// Regions are released below before anything uploads in the new layout.
		com.butter.opt.chunk.vertex.CompactTerrainCodec.setActive(wantCompact);
		VulkanChunkUploadCoalescer.getInstance().dropPending();
		releaseRegionData();
		Minecraft mc = Minecraft.getInstance();
		if (mc != null) {
			mc.execute(() -> {
				if (mc.level != null && mc.levelExtractor != null) {
					mc.levelExtractor.allChanged();
				}
			});
		}
	}

	public boolean isEnabled() {
		if (fallbackTripped.get() || ModCompatDetector.getInstance().shouldYieldTerrainRendererToExternal()) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled
			|| !config.vulkanChunk.vulkanPipelineEnabled
			|| !config.vulkanChunk.optimizeChunkMeshUploads
			|| !config.vulkanChunk.regionMultiDrawBatching) {
			return false;
		}
		ShaderPipelineHints hints = ButterVulkanApi.getInstance().getActivePipelineHints();
		return !hints.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.REGION_MULTI_DRAW_BATCHING);
	}

	public boolean isPhaseDispatchActive() {
		return isEnabled() && !isShadowContext();
	}

	public boolean isFramePreparedForDispatch() {
		return framePreparedForDispatch && isEnabled();
	}

	private static boolean isShadowContext() {
		return VisibilityContextTracker.getMode() == VisibilityContextMode.SHADOW_VIEW
			&& ButterVulkanApi.getInstance().getActivePipelineHints().requiresShadowPass();
	}

	public RenderRegion getOrCreateRegion(long regionKey) {
		synchronized (regionMapLock) {
			RenderRegion existing = regions.get(regionKey);
			if (existing == null) {
				existing = new RenderRegion(regionKey);
				regions.put(regionKey, existing);
			}
			return existing;
		}
	}

	public void removeSubchunk(long sectionNode) {
		SmartTextureAnimationController.getInstance().removeSection(sectionNode);
		long regionKey = RenderRegion.regionKeyForSection(sectionNode);
		RenderRegion region;
		synchronized (regionMapLock) {
			region = regions.get(regionKey);
		}
		if (region != null) {
			if (region.removeSubchunk(sectionNode)) {
				ButterVulkanApi geometryApi = ButterVulkanApi.getInstance();
				if (geometryApi.hasSectionGeometryListeners()) {
					geometryApi.notifySectionRemoved(sectionNode);
				}
			}
			if (region.isEmpty()) {
				synchronized (regionMapLock) {
					regions.remove(regionKey);
				}
				RegionBufferPool.getInstance().unregisterRegion(region, false);
			}
		}
	}

	public void notifyRegionsUploaded() {
		uploadEpoch.incrementAndGet();
	}

	public long getUploadEpoch() {
		return uploadEpoch.get();
	}

	public void updateSectionVisibilityBitmask(long sectionNode, long visBitmask) {
		long regionKey = RenderRegion.regionKeyForSection(sectionNode);
		RenderRegion region;
		synchronized (regionMapLock) {
			region = regions.get(regionKey);
			if (region == null) {
				if (visBitmask == com.butter.opt.visibility.BitwiseVisibilityMask.ALL_VISIBLE_MASK) {
					return;
				}
				region = new RenderRegion(regionKey);
				regions.put(regionKey, region);
			}
		}
		region.setVisibilityBitmask(RenderRegion.localIndex(sectionNode), visBitmask);
	}

	public long getSectionVisibilityBitmask(long sectionNode) {
		long regionKey = RenderRegion.regionKeyForSection(sectionNode);
		RenderRegion region;
		synchronized (regionMapLock) {
			region = regions.get(regionKey);
		}
		if (region == null) {
			return com.butter.opt.visibility.BitwiseVisibilityMask.ALL_VISIBLE_MASK;
		}
		return region.getVisibilityBitmask(RenderRegion.localIndex(sectionNode));
	}

	/** Copies the resident regions into {@code out} (cleared first), for extra passes. */
	public void collectRegions(List<RenderRegion> out) {
		out.clear();
		synchronized (regionMapLock) {
			out.addAll(regions.values());
		}
	}

	public RenderRegion getRegionIfPresent(long regionKey) {
		synchronized (regionMapLock) {
			return regions.get(regionKey);
		}
	}

	/**
	 * Returns an empty vanilla {@code DrawIndirect} for a frame Butter prepared. Vanilla keeps
	 * calling {@code renderGroup} / {@code renderOit} on it, and {@code ChunkSectionsToRenderMixin}
	 * recognises it and swaps in {@link #renderLayers}. If that hook ever fails to run, vanilla
	 * draws nothing for the frame instead of drawing stale geometry.
	 */
	public ChunkSectionsToRender createSentinelIndirectRender(GpuBufferSlice terrainTransformUBO) {
		ChunkSectionsToRender sentinel = new ChunkSectionsToRender.DrawIndirect(
			terrainTransformUBO,
			emptyDrawGroups,
			0,
			terrainTransformUBO
		);
		this.activeSentinel = sentinel;
		return sentinel;
	}

	public boolean isActiveSentinel(Object candidate) {
		return candidate != null && candidate == activeSentinel;
	}

	public void clearActiveSentinel() {
		this.activeSentinel = null;
	}

	/**
	 * Builds GPU-ready {@code ChunkSectionInfo} and {@code VkDrawIndexedIndirectCommand}
	 * batches across all visible {@link RenderRegion}s without per-frame heap allocations.
	 */
	public boolean prepareFrameRegions(
		ObjectArrayList<SectionRenderDispatcher.RenderSection> visibleSections,
		Matrix4fc modelViewMatrix,
		boolean reverseTranslucent,
		long nowMillis,
		long fadeInMillis
	) {
		long frameNum = FramePacingBudget.getInstance().getFrameNumber();
		RegionBufferPool.getInstance().beginFrame(frameNum);

		if (!isEnabled() || visibleSections == null) {
			framePreparedForDispatch = false;
			return false;
		}
		if (isShadowContext()) {
			framePreparedForDispatch = false;
			return false;
		}
		int regCount;
		synchronized (regionMapLock) {
			regCount = regions.size();
		}
		if (regCount == 0) {
			framePreparedForDispatch = false;
			return false;
		}

		boolean trackTiming = ButterMetrics.getInstance().isSubsystemTimingActive();
		long hotStartNanos = trackTiming ? System.nanoTime() : 0L;

		com.butter.opt.visibility.occlusion.HiZOcclusion occlusion = com.butter.opt.visibility.occlusion.HiZOcclusion.getInstance();
		Minecraft occMc = Minecraft.getInstance();
		Vec3 occCam = (occMc != null && occMc.gameRenderer != null && occMc.gameRenderer.mainCamera() != null)
			? occMc.gameRenderer.mainCamera().position()
			: null;
		if (occCam != null) {
			occlusion.beginFrame(modelViewMatrix, occCam.x, occCam.y, occCam.z);
		} else {
			occlusion.beginFrame(null, 0, 0, 0);
		}
		boolean occluding = occlusion.beginTests();
		boolean fogCulling = occCam != null && com.butter.opt.visibility.FogSectionCulling.beginFrame(occCam.x, occCam.y, occCam.z);
		long fogKey = fogCulling ? com.butter.opt.visibility.FogSectionCulling.frameKey() : 0L;
		long occlusionVersion = occlusion.testVersion();

		try {
			int total = visibleSections.size();
			long currentEpoch = uploadEpoch.get();
			long sectionHash = hashVisibleSections(visibleSections, total);
			updateFacingCamera();
			long cameraKey = facingCullActive
				? BlockPos.asLong(camBlockX, camBlockY, camBlockZ)
				: Long.MAX_VALUE;

			if (total > 0 && !lastBuildHadFading && preparedSlices != null) {
				GpuBuffer infoBuf = preparedSlices.chunkSectionInfosSlice().buffer();
				GpuBuffer cmdBuf = preparedSlices.commandBuffer();
				if (infoBuf != null && !infoBuf.isClosed() && cmdBuf != null && !cmdBuf.isClosed()) {
					// Exact reuse check: same ordered section list, no uploads since, same sort direction.
					if (total == lastPreparedInputSize
						&& currentEpoch == lastPreparedUploadEpoch
						&& reverseTranslucent == lastPreparedReverseTranslucent
						&& sectionHash == lastPreparedSectionHash
						&& cameraKey == lastPreparedCameraKey
						&& occlusionVersion == lastPreparedOcclusionVersion
						&& fogKey == lastPreparedFogKey) {
						framePreparedForDispatch = true;
						SmartTextureAnimationController animCtrl = SmartTextureAnimationController.getInstance();
						for (int a = 0; a < activeAnimatedSectionCount; a++) {
							animCtrl.markVisibleSection(activeAnimatedSections[a]);
						}
						ButterDiagnostics.getInstance().recordRegionFastPathHit();
						com.butter.metrics.TerrainGpuStats.getInstance().commandReuseFrames.incrementAndGet();
						return true;
					}
				}
			}

			buildSerial++;
			regionCacheOn = ButterConfigManager.get().vulkanChunk.regionCommandCache;
			// Clear visible section count only on previously active regions.
			for (int i = 0; i < activeRegionCount; i++) {
				activeRegions[i].visibleCount = 0;
				activeRegions[i] = null;
			}
			activeRegionCount = 0;
			activeAnimatedSectionCount = 0;
			SmartTextureAnimationController animCtrl = SmartTextureAnimationController.getInstance();
			ensureInfoStagingCapacity(Math.max(1, total));
			infoStagingBuf.clear();

			int sectionInfoCount = 0;
			// Most draw commands this frame can emit: one per section layer, or one per facing group.
			int maxDraws = 0;
			boolean anyFading = false;
			long occTested = 0L;
			long occHidden = 0L;
			long fogTested = 0L;
			long fogHidden = 0L;
			long occStart = occluding ? System.nanoTime() : 0L;
			boolean sawCompiledMissingFromButter = false;
			long prevRegionKey = Long.MIN_VALUE;
			RenderRegion prevRegion = null;

			synchronized (regionMapLock) {
				for (int i = 0; i < total; i++) {
					SectionRenderDispatcher.RenderSection section = visibleSections.get(i);
					if (section == null) {
						continue;
					}
					long sectionNode = section.getSectionNode();
					long regionKey = RenderRegion.regionKeyForSection(sectionNode);
					RenderRegion region;
					if (regionKey == prevRegionKey) {
						region = prevRegion;
					} else {
						region = regions.get(regionKey);
						prevRegionKey = regionKey;
						prevRegion = region;
					}

					if (region == null) {
						SectionMesh mesh = section.getSectionMesh();
						if (mesh != null && mesh.hasRenderableLayers()) {
							sawCompiledMissingFromButter = true;
						}
						continue;
					}

					int localIdx = RenderRegion.localIndex(sectionNode);
					if (region.layerFlags[localIdx] == 0) {
						SectionMesh mesh = section.getSectionMesh();
						if (mesh != null && mesh.hasRenderableLayers() && mesh != CompiledSectionMesh.UNCOMPILED) {
							sawCompiledMissingFromButter = true;
						}
						continue;
					}
					if (fogCulling) {
						fogTested++;
						if (com.butter.opt.visibility.FogSectionCulling.isHidden(region.originX[localIdx], region.originY[localIdx], region.originZ[localIdx],
							region.geometryBounds[localIdx])) {
							fogHidden++;
							continue;
						}
					}
					if (occluding) {
						occTested++;
						if (occlusion.isOccluded(region.originX[localIdx], region.originY[localIdx], region.originZ[localIdx],
							region.geometryBounds[localIdx])) {
							occHidden++;
							continue;
						}
					}
					if (animCtrl.markEntry(region.animSprites[localIdx])) {
						appendActiveAnimatedSection(sectionNode);
					}

					float vis =fadeInMillis > 0L ? section.getVisibility(nowMillis, fadeInMillis) : 1.0f;
					if (vis < 0.9999f) {
						anyFading = true;
					}

					int infoIdx = sectionInfoCount++;
					infoStagingBuf.putInt(region.originX[localIdx]);
					infoStagingBuf.putInt(region.originY[localIdx]);
					infoStagingBuf.putInt(region.originZ[localIdx]);
					infoStagingBuf.putFloat(vis);

					if (region.visibleCount == 0) {
						appendActiveRegion(region);
					}
					region.visibleLocalIndices[region.visibleCount++] = localIdx;
					region.visibleInfoIndices[localIdx] = infoIdx;
					int flags = region.layerFlags[localIdx];
					for (int l = 0; l < LAYER_COUNT; l++) {
						if ((flags & (1 << l)) != 0) {
							maxDraws += region.hasFacing[localIdx * LAYER_COUNT + l] ? QuadFacingSorter.GROUP_COUNT : 1;
						}
					}
				}
			}

			if (fogCulling) {
				com.butter.opt.visibility.FogSectionCulling.endFrame(fogTested, fogHidden);
			}
			if (occluding) {
				occlusion.endTests(occTested, occHidden, System.nanoTime() - occStart);
			}

			if (sawCompiledMissingFromButter) {
				// Butter is the only owner of terrain geometry, so vanilla has nothing to fall back
				// to. A visible mesh missing from the arenas is one whose upload hasn't been flushed
				// yet (or failed to allocate); draw everything else and don't cache this frame.
				lastPreparedInputSize = -1;
				ButterDiagnostics.getInstance().recordVanillaChunkFallback();
			}

			curInfoCount = sectionInfoCount;
			for (int l = 0; l < LAYER_COUNT; l++) {
				layerBatchCounts[l] = 0;
			}

			ensureCmdStagingCapacity(Math.max(1, maxDraws));
			cmdStagingBuf.clear();

			int cmdCount = 0;
			ChunkSectionLayer[] layers = ChunkSectionLayer.values();

			for (int layerIdx = 0; layerIdx < LAYER_COUNT; layerIdx++) {
				boolean reverse = layers[layerIdx].translucent() && reverseTranslucent;
				byte layerBit = (byte) (1 << layerIdx);
				int layerCmdStart = cmdCount;
				curSectionLayers = 0;
				curQuadsDrawn = 0L;
				curQuadsSkipped = 0L;

				if (!reverse) {
					for (int r = 0; r < activeRegionCount; r++) {
						RenderRegion region = activeRegions[r];
						if (region.getSubchunkCount(layers[layerIdx]) == 0) {
							continue;
						}
						VulkanBufferArena vArena = region.getVertexArena();
						if (vArena == null || vArena.getGpuBuffer() == null) {
							continue;
						}
						cmdCount = appendRegionLayerBatches(
							region, layerIdx, layerBit, false, cmdCount
						);
					}
				} else {
					for (int r = activeRegionCount - 1; r >= 0; r--) {
						RenderRegion region = activeRegions[r];
						if (region.getSubchunkCount(layers[layerIdx]) == 0) {
							continue;
						}
						VulkanBufferArena vArena = region.getVertexArena();
						if (vArena == null || vArena.getGpuBuffer() == null) {
							continue;
						}
						cmdCount = appendRegionLayerBatches(
							region, layerIdx, layerBit, true, cmdCount
						);
					}
				}
				preparedLayerCmds[layerIdx] = cmdCount - layerCmdStart;
				preparedLayerSectionLayers[layerIdx] = curSectionLayers;
				preparedLayerQuadsDrawn[layerIdx] = curQuadsDrawn;
				preparedLayerQuadsSkipped[layerIdx] = curQuadsSkipped;
			}

			preparedSectionInfoCount = sectionInfoCount;
			preparedCmdCount = cmdCount;

			if (sectionInfoCount > 0 && cmdCount > 0) {
				infoStagingBuf.flip();
				cmdStagingBuf.flip();
				if (infoStagingBuf.remaining() != sectionInfoCount * CHUNK_INFO_BYTES
					|| cmdStagingBuf.remaining() != cmdCount * INDIRECT_CMD_BYTES) {
					// What the GPU would read must be exactly what was written; never draw otherwise.
					reportBadDraw(String.format(java.util.Locale.ROOT, "staging holds %d info and %d command bytes for %d sections and %d commands",
						infoStagingBuf.remaining(), cmdStagingBuf.remaining(), sectionInfoCount, cmdCount), 0L, Long.MIN_VALUE, -1);
					preparedSlices = null;
					framePreparedForDispatch = false;
					return false;
				}
				preparedSlices = RegionBufferPool.getInstance().uploadFrameInfoAndCommands(
					frameNum,
					null,
					infoStagingBuf,
					sectionInfoCount * CHUNK_INFO_BYTES,
					cmdStagingBuf,
					cmdCount * INDIRECT_CMD_BYTES
				);
				if (preparedSlices == null) {
					framePreparedForDispatch = false;
					return false;
				}
			} else {
				preparedSlices = null;
			}

			lastActiveRegionCount.set(activeRegionCount);
			lastGroupedSectionCount.set(sectionInfoCount);
			lastUsedIndirectMultiDraw.set(true);
			totalRegionGroupedFrames.incrementAndGet();

			lastPreparedInputSize = total;
			lastPreparedUploadEpoch = currentEpoch;
			lastPreparedReverseTranslucent = reverseTranslucent;
			lastBuildHadFading = anyFading;
			lastPreparedSectionHash = sectionHash;
			lastPreparedCameraKey = cameraKey;
			lastPreparedOcclusionVersion = occlusionVersion;
			lastPreparedFogKey = fogKey;

			framePreparedForDispatch = true;
			return true;
		} catch (Throwable t) {
			framePreparedForDispatch = false;
			tripFallback("prepareFrameRegions", t);
			return false;
		} finally {
			if (trackTiming) {
				ButterDiagnostics.getInstance().recordHotPathNanos(System.nanoTime() - hotStartNanos);
			}
		}
	}

	private int appendRegionLayerBatches(
		RenderRegion region,
		int layerIdx,
		byte layerBit,
		boolean reverse,
		int cmdCount
	) {
		int visCount = region.visibleCount;
		beginSanityRegion(region);
		if (!reverse) {
			VulkanBufferArena cacheIdxArena = region.getCustomIndexArena();
			byte cacheFlags = (byte) ((facingCullActive ? 1 : 0) | (cacheIdxArena != null && cacheIdxArena.getGpuBuffer() != null ? 2 : 0));
			long cacheCamKey = regionCacheOn ? regionCamKey(region) : 0L;
			int cacheDrawVersion = region.drawVersion;
			if (regionCacheOn && regionVisibleUnchanged(region)
				&& region.cacheBuild[layerIdx] >= 0L && region.cacheBuild[layerIdx] >= region.visibleSetBuild
				&& region.cacheDrawVersion[layerIdx] == cacheDrawVersion
				&& region.cacheSaneEpoch[layerIdx] == region.saneEpoch
				&& region.cacheCamKey[layerIdx] == cacheCamKey
				&& region.cacheFlags[layerIdx] == cacheFlags) {
				return replayRegionLayer(region, layerIdx, cmdCount);
			}
			int capStart = cmdCount;
			int capBatchFrom = layerBatchCounts[layerIdx];
			int capSec = curSectionLayers;
			long capQd = curQuadsDrawn;
			long capQs = curQuadsSkipped;
			long capFc = frameFacingCulled;
			long capFd = frameFacingDrawn;
			int[] rec = region.facingPacked;
			int saneEpoch = region.saneEpoch;
			VulkanBufferArena customIdx = region.getCustomIndexArena();
			boolean customIdxReady = customIdx != null && customIdx.getGpuBuffer() != null;

			// Emit draws grouped by index mode (SHARED_QUAD, CUSTOM_SHORT, CUSTOM_INT) so order-independent
			// layers stay coalesced instead of splitting every time modes alternate.
			int sharedStart = cmdCount;
			int sharedDraws = 0;
			boolean hasCustomShort = false;
			boolean hasCustomInt = false;
			for (int k = 0; k < visCount; k++) {
				int localIdx = region.visibleLocalIndices[k];
				if ((region.layerFlags[localIdx] & layerBit) == 0) {
					continue;
				}
				int slot = localIdx * LAYER_COUNT + layerIdx;
				int rb = slot * RenderRegion.FACING_STRIDE;
				int idxCount = rec[rb + RenderRegion.REC_INDEX_COUNT];
				if (idxCount <= 0) {
					continue;
				}
				if (rec[rb + RenderRegion.REC_SANE_EPOCH] != saneEpoch) {
					if (!isSane(region, slot)) {
						continue;
					}
					rec[rb + RenderRegion.REC_SANE_EPOCH] = saneEpoch;
				}
				byte mode = (byte) rec[rb + RenderRegion.REC_MODE];
				if (mode != RenderRegion.INDEX_MODE_SHARED_QUAD) {
					if (customIdxReady) {
						if (mode == RenderRegion.INDEX_MODE_CUSTOM_SHORT) {
							hasCustomShort = true;
						} else if (mode == RenderRegion.INDEX_MODE_CUSTOM_INT) {
							hasCustomInt = true;
						}
					}
					continue;
				}
				if (facingCullActive && rec[rb + RenderRegion.REC_HAS_FACING] != 0) {
					int emitted = emitFacingGroups(region, localIdx, slot, cmdCount);
					curSectionLayers++;
					cmdCount += emitted;
					sharedDraws += emitted;
					continue;
				}
				curSectionLayers++;
				curQuadsDrawn += idxCount / 6;
				ensureCmdStagingCapacity(cmdCount + 1);
				cmdStagingBuf.putInt(idxCount);
				cmdStagingBuf.putInt(1);
				cmdStagingBuf.putInt(rec[rb + RenderRegion.REC_FIRST_INDEX]);
				cmdStagingBuf.putInt(rec[rb + RenderRegion.REC_BASE_VERTEX]);
				cmdStagingBuf.putInt(region.visibleInfoIndices[localIdx]);
				cmdCount++;
				sharedDraws++;
			}
			if (sharedDraws > 0) {
				recordLayerBatch(layerIdx, region, sharedStart * INDIRECT_CMD_BYTES, sharedDraws, RenderRegion.INDEX_MODE_SHARED_QUAD);
			}
			if (hasCustomShort) {
				cmdCount = emitCustomModePass(region, layerIdx, layerBit, visCount, RenderRegion.INDEX_MODE_CUSTOM_SHORT, cmdCount);
			}
			if (hasCustomInt) {
				cmdCount = emitCustomModePass(region, layerIdx, layerBit, visCount, RenderRegion.INDEX_MODE_CUSTOM_INT, cmdCount);
			}
			if (regionCacheOn) {
				captureRegionLayer(region, layerIdx, capStart, cmdCount, capBatchFrom, cacheCamKey, cacheFlags,
					cacheDrawVersion, region.saneEpoch, capSec, capQd, capQs, capFc, capFd);
			}
			return cmdCount;
		}

		byte currentMode = -1;
		int batchStartCmd = cmdCount;
		int batchDrawCount = 0;

		for (int k = visCount - 1; k >= 0; k--) {
			int localIdx = region.visibleLocalIndices[k];
			if ((region.layerFlags[localIdx] & layerBit) == 0) {
				continue;
			}
			int slot = localIdx * LAYER_COUNT + layerIdx;
			int idxCount = region.indexCount[slot];
			if (idxCount <= 0) {
				continue;
			}
			if (!isSane(region, slot)) {
				continue;
			}
			byte mode = region.indexMode[slot];
			if (mode != RenderRegion.INDEX_MODE_SHARED_QUAD) {
				VulkanBufferArena customIdx = region.getCustomIndexArena();
				if (customIdx == null || customIdx.getGpuBuffer() == null) {
					continue;
				}
			}

			if (currentMode != -1 && mode != currentMode) {
				recordLayerBatch(layerIdx, region, batchStartCmd * INDIRECT_CMD_BYTES, batchDrawCount, currentMode);
				batchStartCmd = cmdCount;
				batchDrawCount = 0;
			}
			currentMode = mode;

			curSectionLayers++;
			curQuadsDrawn += idxCount / 6;
			ensureCmdStagingCapacity(cmdCount + 1);
			// VkDrawIndexedIndirectCommand: indexCount, instanceCount=1, firstIndex, baseVertex, baseInstance
			cmdStagingBuf.putInt(idxCount);
			cmdStagingBuf.putInt(1);
			cmdStagingBuf.putInt(region.firstIndex[slot]);
			cmdStagingBuf.putInt(region.baseVertex[slot]);
			cmdStagingBuf.putInt(region.visibleInfoIndices[localIdx]);

			cmdCount++;
			batchDrawCount++;
		}

		if (batchDrawCount > 0) {
			recordLayerBatch(layerIdx, region, batchStartCmd * INDIRECT_CMD_BYTES, batchDrawCount, currentMode);
		}
		return cmdCount;
	}

	// ---- Per-region command cache (opaque/cutout pass) ----
	// When the camera crosses into a new block, every region used to be rebuilt. A region whose visible sections, draw
	// data and position relative to the camera (for facing culling) are unchanged gets the same commands; those are
	// copied from the previous build, with only each command's section info index looked up again.

	/** Serial of the full (non-reused) frame builds, to tell which regions were checked this build. */
	private long buildSerial;
	private int curInfoCount;
	private boolean regionCacheOn;
	private int[] infoToLocal = new int[0];
	private long regionCacheHits;
	private long regionCacheMisses;

	private boolean regionVisibleUnchanged(RenderRegion r) {
		if (r.visibleCheckedBuild == buildSerial) {
			return r.visibleSame;
		}
		int n = r.visibleCount;
		boolean same = n == r.prevVisibleCount && java.util.Arrays.equals(r.visibleLocalIndices, 0, n, r.prevVisible, 0, n);
		if (!same) {
			System.arraycopy(r.visibleLocalIndices, 0, r.prevVisible, 0, n);
			r.prevVisibleCount = n;
			r.visibleSetBuild = buildSerial;
		}
		r.visibleSame = same;
		r.visibleCheckedBuild = buildSerial;
		return same;
	}

	/**
	 * Where the camera is relative to the region, as far as facing culling can tell: per axis either "before every
	 * section", "past every section" (then no group's visibility depends on the exact block), or the exact block.
	 */
	private long regionCamKey(RenderRegion r) {
		if (!facingCullActive) {
			return Long.MIN_VALUE;
		}
		float pMin = r.facingPlaneMin;
		float pMax = r.facingPlaneMax;
		long kx = axisKey(camBlockX, r.getRegionX() << 7, 128, pMin, pMax);
		long ky = axisKey(camBlockY, r.getRegionY() << 6, 64, pMin, pMax);
		long kz = axisKey(camBlockZ, r.getRegionZ() << 7, 128, pMin, pMax);
		return kx | (ky << 21) | (kz << 42);
	}

	private static long axisKey(int cam, int min, int span, float planeMin, float planeMax) {
		// Section origins o run from min to min + span - 16; a group's tests use r = cam - o against its plane.
		if (cam - min + 1 <= planeMin) {
			return 0x1FFFFE; // r < plane for every section and plane, r + 1 > plane for none
		}
		if (cam - (min + span - 16) >= planeMax) {
			return 0x1FFFFF; // the opposite
		}
		return (cam - min + 0x80000) & 0xFFFFF;
	}

	private int replayRegionLayer(RenderRegion r, int layerIdx, int cmdCount) {
		int[] cmds = r.cmdCache[layerIdx];
		int n = r.cmdCacheCount[layerIdx];
		ensureCmdStagingCapacity(cmdCount + Math.max(1, n));
		int[] infos = r.visibleInfoIndices;
		for (int c = 0, p = 0; c < n; c++, p += 5) {
			cmdStagingBuf.putInt(cmds[p]);
			cmdStagingBuf.putInt(cmds[p + 1]);
			cmdStagingBuf.putInt(cmds[p + 2]);
			cmdStagingBuf.putInt(cmds[p + 3]);
			cmdStagingBuf.putInt(infos[cmds[p + 4]]);
		}
		int[] batches = r.batchCache[layerIdx];
		for (int b = 0, p = 0; b < r.batchCacheCount[layerIdx]; b++, p += 3) {
			recordLayerBatch(layerIdx, r, (cmdCount + batches[p]) * INDIRECT_CMD_BYTES, batches[p + 1], (byte) batches[p + 2]);
		}
		long[] st = r.statCache[layerIdx];
		curSectionLayers += (int) st[0];
		curQuadsDrawn += st[1];
		curQuadsSkipped += st[2];
		frameFacingCulled += st[3];
		frameFacingDrawn += st[4];
		regionCacheHits++;
		return cmdCount + n;
	}

	private void captureRegionLayer(RenderRegion r, int layerIdx, int start, int end, int batchFrom, long camKey, byte flags,
			int drawVersion, int saneEpoch, int sec, long qd, long qs, long fc, long fd) {
		int n = end - start;
		int visCount = r.visibleCount;
		if (infoToLocal.length < Math.max(1, curInfoCount)) {
			infoToLocal = new int[Math.max(1024, curInfoCount * 2)];
		}
		for (int k = 0; k < visCount; k++) {
			int local = r.visibleLocalIndices[k];
			int info = r.visibleInfoIndices[local];
			if (info >= 0 && info < infoToLocal.length) {
				infoToLocal[info] = local;
			}
		}
		int[] cmds = r.cmdCache[layerIdx];
		if (cmds == null || cmds.length < n * 5) {
			cmds = new int[Math.max(n * 5, 40)];
			r.cmdCache[layerIdx] = cmds;
		}
		for (int c = 0; c < n; c++) {
			int at = (start + c) * INDIRECT_CMD_BYTES;
			int p = c * 5;
			cmds[p] = cmdStagingBuf.getInt(at);
			cmds[p + 1] = cmdStagingBuf.getInt(at + 4);
			cmds[p + 2] = cmdStagingBuf.getInt(at + 8);
			cmds[p + 3] = cmdStagingBuf.getInt(at + 12);
			int info = cmdStagingBuf.getInt(at + 16);
			if (info < 0 || info >= infoToLocal.length) {
				r.cacheBuild[layerIdx] = -1L; // not expected; just don't cache
				return;
			}
			cmds[p + 4] = infoToLocal[info];
		}
		r.cmdCacheCount[layerIdx] = n;
		BatchSlot[] arr = layerBatches[layerIdx];
		int batchTo = layerBatchCounts[layerIdx];
		int nb = batchTo - batchFrom;
		int[] batches = r.batchCache[layerIdx];
		if (batches == null || batches.length < nb * 3) {
			batches = new int[Math.max(nb * 3, 9)];
			r.batchCache[layerIdx] = batches;
		}
		for (int b = 0; b < nb; b++) {
			BatchSlot s = arr[batchFrom + b];
			if (s.region != r) {
				r.cacheBuild[layerIdx] = -1L;
				return;
			}
			batches[b * 3] = s.cmdOffsetBytes / INDIRECT_CMD_BYTES - start;
			batches[b * 3 + 1] = s.drawCount;
			batches[b * 3 + 2] = s.indexMode;
		}
		r.batchCacheCount[layerIdx] = nb;
		long[] st = r.statCache[layerIdx];
		st[0] = curSectionLayers - sec;
		st[1] = curQuadsDrawn - qd;
		st[2] = curQuadsSkipped - qs;
		st[3] = frameFacingCulled - fc;
		st[4] = frameFacingDrawn - fd;
		r.cacheCamKey[layerIdx] = camKey;
		r.cacheFlags[layerIdx] = flags;
		r.cacheDrawVersion[layerIdx] = drawVersion;
		r.cacheSaneEpoch[layerIdx] = saneEpoch;
		r.cacheBuild[layerIdx] = buildSerial;
		regionCacheMisses++;
	}

	public long takeRegionCacheHits() {
		long h = regionCacheHits;
		regionCacheHits = 0L;
		return h;
	}

	public long takeRegionCacheMisses() {
		long m = regionCacheMisses;
		regionCacheMisses = 0L;
		return m;
	}

	/** Per-section facing counts, added up in plain fields and published once per frame. */
	private long frameFacingCulled;
	private long frameFacingDrawn;

	private void updateFacingCamera() {
		if (frameFacingCulled != 0L || frameFacingDrawn != 0L) {
			facingQuadsCulled.addAndGet(frameFacingCulled);
			facingQuadsDrawn.addAndGet(frameFacingDrawn);
			frameFacingCulled = 0L;
			frameFacingDrawn = 0L;
		}
		ButterConfig config = ButterConfigManager.get();
		Minecraft mc = Minecraft.getInstance();
		Vec3 cam = (mc != null && mc.gameRenderer != null && mc.gameRenderer.mainCamera() != null)
			? mc.gameRenderer.mainCamera().position()
			: null;
		facingCullActive = cam != null && config.general.modEnabled && config.visibility.directionalFaceCulling;
		if (facingCullActive) {
			camBlockX = Mth.floor(cam.x);
			camBlockY = Mth.floor(cam.y);
			camBlockZ = Mth.floor(cam.z);
		}
	}

	/**
	 * Emits the facing groups of one shared-quad section layer that can face the camera, merging
	 * adjacent ones into a single command. The camera is known to lie within its block, so a group
	 * is dropped only when every face in it is behind the camera wherever it is in that block.
	 *
	 * @return the number of commands written
	 */
	private int emitFacingGroups(RenderRegion region, int localIdx, int slot, int cmdCount) {
		int[] packed = region.facingPacked;
		int pb = slot * RenderRegion.FACING_STRIDE;
		int mask = packed[pb + RenderRegion.FACING_MASK_AT];
		int ox = region.originX[localIdx];
		int oy = region.originY[localIdx];
		int oz = region.originZ[localIdx];
		int info = region.visibleInfoIndices[localIdx];
		int baseVertex = packed[pb + RenderRegion.REC_BASE_VERTEX];
		// Which groups face the camera, worked out once per section: same tests vanilla-side culling relies on (camera within its block).
		int rx = camBlockX - ox;
		int ry = camBlockY - oy;
		int rz = camBlockZ - oz;
		int pp = pb + RenderRegion.FACING_PLANES_AT;
		int visible = 1 << QuadFacingSorter.UNASSIGNED;
		if (ry < Float.intBitsToFloat(packed[pp])) visible |= 1 << 1;
		if (ry + 1 > Float.intBitsToFloat(packed[pp + 1])) visible |= 1 << 2;
		if (rz < Float.intBitsToFloat(packed[pp + 2])) visible |= 1 << 3;
		if (rz + 1 > Float.intBitsToFloat(packed[pp + 3])) visible |= 1 << 4;
		if (rx < Float.intBitsToFloat(packed[pp + 4])) visible |= 1 << 5;
		if (rx + 1 > Float.intBitsToFloat(packed[pp + 5])) visible |= 1 << 6;

		int written = 0;
		int quadCursor = 0;
		int runStart = -1;
		int runQuads = 0;
		long culled = 0L;
		for (int g = 0; g < QuadFacingSorter.GROUP_COUNT; g++) {
			if ((mask & (1 << g)) == 0) {
				continue;
			}
			int quads = packed[pb + g];
			if ((visible & (1 << g)) != 0) {
				if (runStart < 0) {
					runStart = quadCursor;
				}
				runQuads += quads;
			} else {
				culled += quads;
				if (runStart >= 0) {
					writeQuadRange(runStart, runQuads, baseVertex, info, cmdCount + written);
					written++;
					runStart = -1;
					runQuads = 0;
				}
			}
			quadCursor += quads;
		}
		if (runStart >= 0) {
			writeQuadRange(runStart, runQuads, baseVertex, info, cmdCount + written);
			written++;
		}
		frameFacingCulled += culled;
		frameFacingDrawn += quadCursor - culled;
		curQuadsSkipped += culled;
		curQuadsDrawn += quadCursor - culled;
		return written;
	}

	private void writeQuadRange(int firstQuad, int quads, int baseVertex, int info, int cmdIndex) {
		ensureCmdStagingCapacity(cmdIndex + 1);
		// Shared quad index buffer: quad q uses indices [6q, 6q + 6), vertices offset by baseVertex.
		cmdStagingBuf.putInt(quads * 6);
		cmdStagingBuf.putInt(1);
		cmdStagingBuf.putInt(firstQuad * 6);
		cmdStagingBuf.putInt(baseVertex);
		cmdStagingBuf.putInt(info);
	}

	public long getFacingQuadsCulled() {
		return facingQuadsCulled.get();
	}

	public long getFacingQuadsDrawn() {
		return facingQuadsDrawn.get();
	}

	private int sanityVertexCap;
	private int sanityIndexCap;
	private int sanitySharedQuad;
	private static final java.util.concurrent.atomic.AtomicLong BAD_DRAWS = new java.util.concurrent.atomic.AtomicLong();

	private void beginSanityRegion(RenderRegion region) {
		VulkanBufferArena v = region.getVertexArena();
		VulkanBufferArena i = region.getCustomIndexArena();
		sanityVertexCap = v != null ? v.getTotalCapacityBytes() : 0;
		sanityIndexCap = i != null ? i.getTotalCapacityBytes() : 0;
		sanitySharedQuad = SharedQuadIndexBuffer.getInstance().getCapacityIndices();
		if (region.saneVertexCap != sanityVertexCap || region.saneIndexCap != sanityIndexCap || region.saneSharedQuad != sanitySharedQuad) {
			region.saneVertexCap = sanityVertexCap;
			region.saneIndexCap = sanityIndexCap;
			region.saneSharedQuad = sanitySharedQuad;
			region.saneEpoch = region.saneEpoch == Integer.MAX_VALUE ? 1 : region.saneEpoch + 1;
		}
	}

	/** Skips (and reports) a draw that would read outside its buffers on the GPU. */
	private boolean isSane(RenderRegion region, int slot) {
		if (region.isDrawSlotSane(slot, sanityVertexCap, sanityIndexCap, sanitySharedQuad)) {
			return true;
		}
		reportBadDraw(String.format(java.util.Locale.ROOT,
			"draw out of bounds: %d indices from %d (mode %d), %d vertices from %d; arenas %d / %d bytes, shared quads %d",
			region.indexCount[slot], region.firstIndex[slot], region.indexMode[slot], region.vertexCount[slot],
			region.baseVertex[slot], sanityVertexCap, sanityIndexCap, sanitySharedQuad),
			region.getRegionKey(), Long.MIN_VALUE, slot % RenderRegion.LAYER_COUNT);
		return false;
	}

	/** Logs the first bad draws, then every 1000th, so a mismatch shows in the log without flooding it. */
	public static void reportBadDraw(String what, long regionKey, long sectionNode, int layerIdx) {
		long n = BAD_DRAWS.incrementAndGet();
		if (n <= 20 || n % 1000 == 0) {
			ButterClientMod.LOGGER.warn("[Butter] Skipped terrain draw #{} ({}): region {}, section {}, layer {}.",
				n, what, regionKey, sectionNode == Long.MIN_VALUE ? "?" : String.valueOf(sectionNode), layerIdx);
		}
	}

	private int emitCustomModePass(
		RenderRegion region,
		int layerIdx,
		byte layerBit,
		int visCount,
		byte targetMode,
		int cmdCount
	) {
		int start = cmdCount;
		int draws = 0;
		for (int k = 0; k < visCount; k++) {
			int localIdx = region.visibleLocalIndices[k];
			if ((region.layerFlags[localIdx] & layerBit) == 0) {
				continue;
			}
			int slot = localIdx * LAYER_COUNT + layerIdx;
			int idxCount = region.indexCount[slot];
			if (idxCount <= 0 || region.indexMode[slot] != targetMode) {
				continue;
			}
			if (!isSane(region, slot)) {
				continue;
			}
			curSectionLayers++;
			curQuadsDrawn += idxCount / 6;
			ensureCmdStagingCapacity(cmdCount + 1);
			cmdStagingBuf.putInt(idxCount);
			cmdStagingBuf.putInt(1);
			cmdStagingBuf.putInt(region.firstIndex[slot]);
			cmdStagingBuf.putInt(region.baseVertex[slot]);
			cmdStagingBuf.putInt(region.visibleInfoIndices[localIdx]);
			cmdCount++;
			draws++;
		}
		if (draws > 0) {
			recordLayerBatch(layerIdx, region, start * INDIRECT_CMD_BYTES, draws, targetMode);
		}
		return cmdCount;
	}

	private void recordLayerBatch(
		int layerIdx,
		RenderRegion region,
		int cmdOffsetBytes,
		int drawCount,
		byte indexMode
	) {
		BatchSlot[] arr = layerBatches[layerIdx];
		int idx = layerBatchCounts[layerIdx];
		if (idx > 0) {
			BatchSlot prev = arr[idx - 1];
			if (prev.region == region
				&& prev.indexMode == indexMode
				&& prev.cmdOffsetBytes + prev.drawCount * INDIRECT_CMD_BYTES == cmdOffsetBytes) {
				prev.drawCount += drawCount;
				return;
			}
		}
		if (idx >= arr.length) {
			int nextLen = arr.length * 2;
			BatchSlot[] grown = new BatchSlot[nextLen];
			System.arraycopy(arr, 0, grown, 0, arr.length);
			for (int i = arr.length; i < nextLen; i++) {
				grown[i] = new BatchSlot();
			}
			arr = grown;
			layerBatches[layerIdx] = arr;
		}
		BatchSlot slot = arr[idx];
		slot.region = region;
		slot.cmdOffsetBytes = cmdOffsetBytes;
		slot.drawCount = drawCount;
		slot.indexMode = indexMode;
		layerBatchCounts[layerIdx] = idx + 1;
	}

	/**
	 * Dispatches all prepared region multi-draw indirect batches directly into Vulkan {@link RenderPass},
	 * firing {@link ButterVulkanApi} phase callbacks and recording execution telemetry.
	 */
	public boolean renderLayers(
		ChunkSectionLayer[] layers,
		GpuBufferSlice terrainTransformUBO,
		GpuSampler sampler,
		RenderPass renderPass,
		GpuTextureView blockAtlas,
		GpuTextureView lightmap,
		RenderPipeline singlePipelineOverride,
		RenderPipeline multiDrawPipelineOverride
	) {
		if (!framePreparedForDispatch || layers == null || renderPass == null || terrainTransformUBO == null) {
			return false;
		}
		if (preparedSectionInfoCount == 0 || preparedCmdCount == 0 || preparedSlices == null) {
			// Empty terrain pass (e.g. player looking strictly at open sky).
			return true;
		}

		try {
			GpuBuffer sharedQuadBuf = SharedQuadIndexBuffer.getInstance().getBuffer();
			IndexType sharedQuadType = SharedQuadIndexBuffer.getInstance().getIndexType();

			int maxDraws = RenderSystem.getDevice().getDeviceInfo().limits().maxDrawIndirectDrawCount();
			boolean indirectSupported = maxDraws >= 1;
			if (!indirectSupported) {
				// GPU lacks indirect multi-draw: gracefully fall back to vanilla single-draw path.
				framePreparedForDispatch = false;
				return false;
			}

			renderPass.setUniform("TerrainUniform", terrainTransformUBO);
			renderPass.setUniform("Sampler0", blockAtlas, sampler);
			renderPass.setUniform(
				"Sampler2",
				lightmap,
				RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)
			);
			renderPass.setVertexBuffer(1, preparedSlices.chunkSectionInfosSlice());
			boolean compact = com.butter.opt.chunk.vertex.CompactTerrainCodec.isActive();
			int expectedStride = com.butter.opt.chunk.vertex.CompactTerrainCodec.regionStride();

			GpuBuffer cmdBuffer = preparedSlices.commandBuffer();
			ButterVulkanApi api = ButterVulkanApi.getInstance();
			boolean dispatchPhases = api.hasActivePhaseListeners();
			VulkanFrameContext phaseCtx = dispatchPhases ? buildFrameContext() : null;

			long drawnRegions = 0L;
			long emittedBatches = 0L;
			long renderedSections = 0L;

			for (int li = 0; li < layers.length; li++) {
				ChunkSectionLayer layer = layers[li];
				RenderPhase phase = dispatchPhases ? toRenderPhase(layer) : null;
				if (dispatchPhases) {
					api.dispatchBeforePhase(phase, phaseCtx);
				}

				renderPass.pushDebugGroup(() -> "Butter Region " + layer.label());
				try {
					int layerIdx = layer.ordinal();
					int batchCount = layerBatchCounts[layerIdx];
					if (batchCount > 0) {
						RenderPipeline pipeline = multiDrawPipelineOverride != null
							? multiDrawPipelineOverride
							: layer.pipeline(true);
						if (compact) {
							pipeline = com.butter.opt.chunk.vertex.CompactTerrainPipelines.twinOf(pipeline);
						}
						if (pipeline == null) {
							continue; // An override that cannot read compact vertices (logged once).
						}
						com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline compiled = compact
							? com.butter.opt.chunk.vertex.CompactTerrainPipelines.compile(pipeline)
							: RenderSystem.getCompiledPipeline(pipeline);
						if (compiled == null) {
							continue;
						}
						renderPass.setPipeline(compiled);

						BatchSlot[] batches = layerBatches[layerIdx];
						GpuBuffer lastVertexBound = null;
						GpuBuffer lastIndexBound = null;
						IndexType lastIndexTypeBound = null;

						for (int b = 0; b < batchCount; b++) {
							BatchSlot batch = batches[b];
							if (batch.drawCount <= 0 || batch.region == null) {
								continue;
							}
							VulkanBufferArena vArena = batch.region.getVertexArena();
							if (vArena == null || batch.region.getVertexStrideBytes() != expectedStride) {
								continue;
							}
							GpuBufferSlice vSlice = vArena.getGpuBufferSlice();
							GpuBuffer vBuf = vArena.getGpuBuffer();
							if (vSlice == null || vBuf == null || vBuf.isClosed()) {
								continue;
							}

							GpuBuffer idxBuf;
							IndexType idxType;
							if (batch.indexMode == RenderRegion.INDEX_MODE_SHARED_QUAD) {
								idxBuf = sharedQuadBuf;
								idxType = sharedQuadType;
							} else {
								VulkanBufferArena iArena = batch.region.getCustomIndexArena();
								idxBuf = iArena != null ? iArena.getGpuBuffer() : null;
								idxType = (batch.indexMode == RenderRegion.INDEX_MODE_CUSTOM_SHORT)
									? IndexType.SHORT
									: IndexType.INT;
							}
							if (idxBuf == null || idxBuf.isClosed()) {
								continue;
							}

							if (vBuf != lastVertexBound) {
								renderPass.setVertexBuffer(0, vSlice);
								lastVertexBound = vBuf;
							}
							if (idxBuf != lastIndexBound || idxType != lastIndexTypeBound) {
								renderPass.setIndexBuffer(idxBuf, idxType);
								lastIndexBound = idxBuf;
								lastIndexTypeBound = idxType;
							}

							long cmdOffset = batch.cmdOffsetBytes;
							int remainingDraws = batch.drawCount;
							while (remainingDraws > 0) {
								int chunk = Math.min(remainingDraws, maxDraws);
								renderPass.drawIndexedIndirect(
									cmdBuffer.slice(cmdOffset, (long) chunk * INDIRECT_CMD_BYTES),
									chunk
								);
								emittedBatches++;
								remainingDraws -= chunk;
								cmdOffset += (long) chunk * INDIRECT_CMD_BYTES;
							}

							drawnRegions++;
							renderedSections += batch.drawCount;
						}
					}
				} finally {
					renderPass.popDebugGroup();
					if (dispatchPhases) {
						api.dispatchAfterPhase(phase, phaseCtx);
					}
				}
			}

			ButterDiagnostics.getInstance().recordButterTerrainDispatch(
				drawnRegions,
				emittedBatches,
				renderedSections
			);
			recordGpuStats(layers, emittedBatches);
			return true;
		} catch (Throwable t) {
			framePreparedForDispatch = false;
			tripFallback("renderLayers", t);
			return false;
		}
	}

	/** Adds what this call drew (vanilla draws the opaque layers and the translucent one in separate calls). */
	private void recordGpuStats(ChunkSectionLayer[] layers, long multiDraws) {
		com.butter.metrics.TerrainGpuStats stats = com.butter.metrics.TerrainGpuStats.getInstance();
		long frame = FramePacingBudget.getInstance().getFrameNumber();
		if (frame != lastStatsFrame) {
			lastStatsFrame = frame;
			stats.dispatchFrames.incrementAndGet();
		}
		stats.multiDrawCalls.addAndGet(multiDraws);
		for (ChunkSectionLayer layer : layers) {
			int l = layer.ordinal();
			stats.indirectCommands.addAndGet(preparedLayerCmds[l]);
			stats.sectionLayers.addAndGet(preparedLayerSectionLayers[l]);
			stats.quadsDrawn.addAndGet(preparedLayerQuadsDrawn[l]);
			stats.quadsSkippedByFacing.addAndGet(preparedLayerQuadsSkipped[l]);
		}
	}

	private void appendActiveRegion(RenderRegion region) {
		if (activeRegionCount >= activeRegions.length) {
			RenderRegion[] grown = new RenderRegion[activeRegions.length * 2];
			System.arraycopy(activeRegions, 0, grown, 0, activeRegions.length);
			activeRegions = grown;
		}
		activeRegions[activeRegionCount++] = region;
	}

	private void appendActiveAnimatedSection(long sectionNode) {
		if (activeAnimatedSectionCount >= activeAnimatedSections.length) {
			long[] grown = new long[activeAnimatedSections.length * 2];
			System.arraycopy(activeAnimatedSections, 0, grown, 0, activeAnimatedSections.length);
			activeAnimatedSections = grown;
		}
		activeAnimatedSections[activeAnimatedSectionCount++] = sectionNode;
	}

	private void ensureInfoStagingCapacity(int sectionCount) {
		int needed = sectionCount * CHUNK_INFO_BYTES;
		if (infoStagingBuf.capacity() < needed) {
			int nextCap = Math.max(needed, infoStagingBuf.capacity() * 2);
			// Keep what was already written: callers grow the buffer midway through a frame.
			ByteBuffer grown = ByteBuffer.allocateDirect(nextCap).order(ByteOrder.LITTLE_ENDIAN);
			infoStagingBuf.flip();
			grown.put(infoStagingBuf);
			infoStagingBuf = grown;
		}
	}

	private void ensureCmdStagingCapacity(int drawCount) {
		int needed = drawCount * INDIRECT_CMD_BYTES;
		if (cmdStagingBuf.capacity() < needed) {
			int nextCap = Math.max(needed, cmdStagingBuf.capacity() * 2);
			// Keep the commands already written. Dropping them (as before) left the GPU reading the
			// unwritten tail of the indirect buffer: garbage counts of billions of indices or instances,
			// a draw that never ends, so the GPU hung until the driver reset it.
			ByteBuffer grown = ByteBuffer.allocateDirect(nextCap).order(ByteOrder.LITTLE_ENDIAN);
			cmdStagingBuf.flip();
			grown.put(cmdStagingBuf);
			cmdStagingBuf = grown;
		}
	}

	private static long hashVisibleSections(
		ObjectArrayList<SectionRenderDispatcher.RenderSection> visibleSections,
		int total
	) {
		long h = 0x9E3779B97F4A7C15L ^ total;
		for (int i = 0; i < total; i++) {
			SectionRenderDispatcher.RenderSection section = visibleSections.get(i);
			long node = section != null ? section.getSectionNode() : 0L;
			h = (h ^ node) * 0x100000001B3L;
			h ^= h >>> 29;
		}
		return h;
	}

	private void invalidatePreparedCache() {
		preparedSlices = null;
		framePreparedForDispatch = false;
		lastPreparedUploadEpoch = -1L;
		lastPreparedInputSize = -1;
		lastPreparedSectionHash = 0L;
		activeSentinel = null;
	}

	public VulkanFrameContext buildFrameContext() {
		Minecraft mc = Minecraft.getInstance();
		VulkanFrameContext.Builder builder = VulkanFrameContext.builder()
			.frameIndex(phaseFrameCounter.incrementAndGet())
			.frameTimeCounterSeconds((System.nanoTime() & 0xFFFFFFFFL) / 1_000_000_000.0f)
			.shadowPassActive(false)
			.renderRegionCount(lastActiveRegionCount.get())
			.multiDrawIndirect(lastUsedIndirectMultiDraw.get());

		if (mc != null && mc.gameRenderer != null) {
			Camera cam = mc.gameRenderer.mainCamera();
			Vec3 camPos = cam != null ? cam.position() : null;
			if (camPos != null) {
				builder.cameraPosition(camPos.x, camPos.y, camPos.z);
			}
		}
		if (mc != null && mc.level != null) {
			builder.worldTimeTicks(mc.level.getGameTime());
			if (mc.level.dimension() != null && mc.level.dimension().identifier() != null) {
				builder.dimensionId(mc.level.dimension().identifier().toString());
			}
			builder.rainStrength(mc.level.getRainLevel(1.0f));
		}
		if (mc != null && mc.getWindow() != null) {
			builder.viewport(mc.getWindow().getWidth(), mc.getWindow().getHeight());
		}
		return builder.build();
	}

	public static RenderPhase toRenderPhase(ChunkSectionLayer layer) {
		return switch (layer) {
			case SOLID -> RenderPhase.TERRAIN_SOLID;
			case CUTOUT -> RenderPhase.TERRAIN_CUTOUT;
			case TRANSLUCENT -> RenderPhase.TERRAIN_TRANSLUCENT;
		};
	}

	public int getActiveRegionCount() {
		return lastActiveRegionCount.get();
	}

	public int getGroupedSectionCount() {
		return lastGroupedSectionCount.get();
	}

	public int getTrackedRegionCount() {
		synchronized (regionMapLock) {
			return regions.size();
		}
	}

	public boolean isUsingIndirectMultiDraw() {
		return lastUsedIndirectMultiDraw.get();
	}

	public long getTotalRegionGroupedFrames() {
		return totalRegionGroupedFrames.get();
	}

	/** Full reset (dispose / world change): drops region data and clears a tripped fallback. */
	public void reset() {
		releaseRegionData();
		com.butter.opt.visibility.occlusion.HiZOcclusion.getInstance().reset();
		ButterVulkanApi.getInstance().notifyAllSectionsCleared();
		AuxTerrainPassRenderer.getInstance().reset();
		fallbackTripped.set(false);
	}

	/** Frees every region arena and per-frame state without touching the fallback flag. */
	private void releaseRegionData() {
		synchronized (regionMapLock) {
			for (RenderRegion region : regions.values()) {
				if (region != null) {
					region.releaseGpuArenas(true);
				}
			}
			regions.clear();
		}
		for (int i = 0; i < activeRegionCount; i++) {
			activeRegions[i] = null;
		}
		activeRegionCount = 0;
		activeAnimatedSectionCount = 0;
		for (int l = 0; l < LAYER_COUNT; l++) {
			layerBatchCounts[l] = 0;
			BatchSlot[] arr = layerBatches[l];
			for (int b = 0; b < arr.length; b++) {
				arr[b].region = null;
			}
		}
		invalidatePreparedCache();
		uploadEpoch.incrementAndGet();
		lastActiveRegionCount.set(0);
		lastGroupedSectionCount.set(0);
		lastUsedIndirectMultiDraw.set(true);
	}

	public void tripFallback(String stage, Throwable error) {
		com.butter.opt.chunk.buffer.RegionBufferPool.getInstance().logMemory("terrain fallback");
		if (fallbackTripped.compareAndSet(false, true)) {
			framePreparedForDispatch = false;
			ButterDiagnostics.getInstance().recordFallback();
			ButterClientMod.LOGGER.warn(
				"[Butter] TerrainRenderRegionManager tripped safe fallback at {}: {}",
				stage,
				error != null ? error.getMessage() : "unknown error",
				error
			);
		}
	}

	private static final class BatchSlot {
		private RenderRegion region;
		private int cmdOffsetBytes;
		private int drawCount;
		private byte indexMode;
	}
}
