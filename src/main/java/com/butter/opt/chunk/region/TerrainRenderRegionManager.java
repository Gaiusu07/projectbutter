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
import com.butter.opt.visibility.gpu.GpuOcclusionCuller;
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
import org.lwjgl.system.MemoryUtil;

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
	private static final int CULL_SECTION_BYTES = 16;
	private static final int INITIAL_REGION_SLOTS = 256;
	private static final int INITIAL_BATCH_SLOTS = 128;

	private static final TerrainRenderRegionManager INSTANCE = new TerrainRenderRegionManager();

	private final EnumMap<ChunkSectionLayer, List<ChunkSectionsToRender.GpuMultiDrawIndexedIndirect>> emptyDrawGroups;
	private final Long2ObjectOpenHashMap<RenderRegion> regions = new Long2ObjectOpenHashMap<>(INITIAL_REGION_SLOTS);
	/** {@link RenderRegion#gpuSlot} numbers in use; guarded by {@link #regionMapLock}. */
	private final java.util.BitSet regionSlots = new java.util.BitSet(INITIAL_REGION_SLOTS);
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

	/** Per section of the info buffer: its geometry box and its place in the visibility history (GPU culling only). */
	private ByteBuffer sectionStagingBuf = ByteBuffer.allocateDirect(INITIAL_REGION_SLOTS * 16 * CULL_SECTION_BYTES)
		.order(ByteOrder.LITTLE_ENDIAN);

	/** Below these, waking the helper threads costs more than they save. */
	private static final int THREADED_MIN_SECTIONS = 2048;
	private static final int THREADED_MIN_REGIONS = 12;
	private static final int PIECE_SECTIONS = 256;
	private static final int PIECE_STRIDE = 16;
	private static final int CMD_INTS = 4;
	private static final int FOUND_FADING = 1 << 8;
	private static final int FOUND_ANIMATED = 1 << 9;
	private static final int FOUND_INDEX_SHIFT = 10;
	private static final ChunkSectionLayer[] LAYERS = ChunkSectionLayer.values();

	private DrawListThreads threads;
	private boolean threadsAsked;
	private final java.util.function.IntConsumer findPiece = this::findPiece;
	private final java.util.function.IntConsumer buildRegion = r -> buildRegionCommands(activeRegions[r]);
	private final java.util.function.IntConsumer writeRegion = r -> writeRegionCommands(activeRegions[r]);
	// What the pieces of the list being built read; set before they start.
	private ObjectArrayList<SectionRenderDispatcher.RenderSection> jobSections;
	private int jobTotal;
	private long jobNowMillis;
	private long jobFadeMillis;
	private boolean jobGpuCulling;
	private boolean jobFogCulling;
	private boolean jobOccluding;
	private boolean jobReverseTranslucent;
	private int jobInfoCount;
	private int jobSharedQuadIndices;
	private long jobCommands;
	/** What each piece found: drawn sections, fog tested and hidden, tested and hidden behind terrain, any missing. */
	private int[] pieceCounts = new int[16 * PIECE_STRIDE];
	/** Per section drawn: its region, and packed its place in the visible list, two flags and its local index. */
	private RenderRegion[] foundRegions = new RenderRegion[4096];
	private int[] foundSections = new int[4096];

	private void findPiece(int piece) {
		findSections(piece, piece * PIECE_SECTIONS, Math.min(jobTotal, (piece + 1) * PIECE_SECTIONS));
	}

	private final BatchSlot[][] layerBatches = new BatchSlot[LAYER_COUNT][];
	private final int[] layerBatchCounts = new int[LAYER_COUNT];

	private RegionBufferPool.FrameUploadSlices preparedSlices;
	private volatile boolean framePreparedForDispatch = false;
	private int preparedSectionInfoCount = 0;
	private int preparedCmdCount = 0;
	private boolean lastPreparedReverseTranslucent = false;
	/** Sections still fading in, with their place in the info buffer: the only thing that changes while the rest is reused. */
	private SectionRenderDispatcher.RenderSection[] fadingSections = new SectionRenderDispatcher.RenderSection[64];
	private int[] fadingInfos = new int[64];
	private int fadingCount;
	private long lastPreparedFadeMillis;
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
	private boolean lastPreparedGpuCulling;
	private int preparedOpaqueCmdCount;
	private OpaqueDraw opaqueDraw;
	private boolean drawingOpaqueAgain;
	private final java.util.concurrent.atomic.AtomicLong facingQuadsCulled = new java.util.concurrent.atomic.AtomicLong();
	private final java.util.concurrent.atomic.AtomicLong facingQuadsDrawn = new java.util.concurrent.atomic.AtomicLong();
	// What the prepared commands hold, per layer, so every drawn frame can be counted (TerrainGpuStats).
	private final int[] preparedLayerCmds = new int[LAYER_COUNT];
	private final int[] preparedLayerSectionLayers = new int[LAYER_COUNT];
	private final long[] preparedLayerQuadsDrawn = new long[LAYER_COUNT];
	private final long[] preparedLayerQuadsSkipped = new long[LAYER_COUNT];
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
					com.butter.opt.chunk.cache.SectionMeshCache.rebuildAll(mc);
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

	private RenderRegion createRegionLocked(long regionKey) {
		int slot = regionSlots.nextClearBit(0);
		regionSlots.set(slot);
		return new RenderRegion(regionKey, slot);
	}

	public RenderRegion getOrCreateRegion(long regionKey) {
		synchronized (regionMapLock) {
			RenderRegion existing = regions.get(regionKey);
			if (existing == null) {
				existing = createRegionLocked(regionKey);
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
					if (regions.remove(regionKey) != null) {
						regionSlots.clear(region.gpuSlot);
					}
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
				region = createRegionLocked(regionKey);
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
		GpuOcclusionCuller gpuCuller = GpuOcclusionCuller.getInstance();
		opaqueDraw = null;
		boolean gpuCulling = occCam != null && gpuCuller.beginFrame(modelViewMatrix, occCam.x, occCam.y, occCam.z);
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

			if (total > 0 && preparedSlices != null) {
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
						&& fogKey == lastPreparedFogKey
						&& fadeInMillis == lastPreparedFadeMillis
						&& gpuCulling == lastPreparedGpuCulling
						&& (!gpuCulling || setUpGpuCulling(gpuCuller, true))) {
						updateFading(nowMillis, fadeInMillis);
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
			clearFading();
			ensureStagingCapacity(total, gpuCulling);
			DrawListThreads helpers = total >= THREADED_MIN_SECTIONS ? helperThreads() : null;
			jobSections = visibleSections;
			jobTotal = total;
			jobNowMillis = nowMillis;
			jobFadeMillis = fadeInMillis;
			jobGpuCulling = gpuCulling;
			jobFogCulling = fogCulling;
			jobOccluding = occluding;
			long occStart = occluding ? System.nanoTime() : 0L;
			int pieces = 1;
			synchronized (regionMapLock) {
				// Nothing changes the map while the pieces read it.
				if (helpers == null) {
					findSections(0, 0, total);
				} else {
					pieces = (total + PIECE_SECTIONS - 1) / PIECE_SECTIONS;
					if (pieceCounts.length < pieces * PIECE_STRIDE) {
						pieceCounts = new int[pieces * 2 * PIECE_STRIDE];
					}
					helpers.run(findPiece, pieces);
				}
			}
			jobSections = null;

			int sectionInfoCount = 0;
			int fogTested = 0;
			int fogHidden = 0;
			int occTested = 0;
			int occHidden = 0;
			boolean sawCompiledMissingFromButter = false;
			for (int piece = 0; piece < pieces; piece++) {
				int pc = piece * PIECE_STRIDE;
				int from = piece * PIECE_SECTIONS;
				int found = pieceCounts[pc];
				fogTested += pieceCounts[pc + 1];
				fogHidden += pieceCounts[pc + 2];
				occTested += pieceCounts[pc + 3];
				occHidden += pieceCounts[pc + 4];
				sawCompiledMissingFromButter |= pieceCounts[pc + 5] != 0;
				if (from != sectionInfoCount && found > 0) {
					// Close the gap the pieces before left.
					infoStagingBuf.put(sectionInfoCount * CHUNK_INFO_BYTES, infoStagingBuf, from * CHUNK_INFO_BYTES, found * CHUNK_INFO_BYTES);
					if (gpuCulling) {
						sectionStagingBuf.put(sectionInfoCount * CULL_SECTION_BYTES, sectionStagingBuf, from * CULL_SECTION_BYTES, found * CULL_SECTION_BYTES);
					}
				}
				for (int e = from; e < from + found; e++) {
					RenderRegion region = foundRegions[e];
					int packed = foundSections[e];
					int localIdx = packed & 0xFF;
					if ((packed & (FOUND_ANIMATED | FOUND_FADING)) != 0) {
						SectionRenderDispatcher.RenderSection section = visibleSections.get(packed >>> FOUND_INDEX_SHIFT);
						if ((packed & FOUND_ANIMATED) != 0) {
							appendActiveAnimatedSection(section.getSectionNode());
						}
						if ((packed & FOUND_FADING) != 0) {
							addFading(section, sectionInfoCount);
						}
					}
					if (region.visibleCount == 0) {
						appendActiveRegion(region);
					}
					region.visibleLocalIndices[region.visibleCount++] = localIdx;
					region.visibleInfoIndices[localIdx] = sectionInfoCount++;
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
				// yet (or failed to allocate); draw everything else.
				ButterDiagnostics.getInstance().recordVanillaChunkFallback();
			}

			// Each region's commands, kept from the last list or worked out again, on any thread.
			jobReverseTranslucent = reverseTranslucent;
			jobInfoCount = sectionInfoCount;
			jobSharedQuadIndices = SharedQuadIndexBuffer.getInstance().getCapacityIndices();
			if (activeRegionCount < THREADED_MIN_REGIONS) {
				helpers = null;
			}
			runForRegions(helpers, buildRegion);

			// Every region's place in the list is known now, so the regions can be written side by side.
			int cmdCount = 0;
			for (int layerIdx = 0; layerIdx < LAYER_COUNT; layerIdx++) {
				layerBatchCounts[layerIdx] = 0;
				boolean reverse = LAYERS[layerIdx].translucent() && reverseTranslucent;
				int layerCmdStart = cmdCount;
				int sectionLayers = 0;
				long quadsDrawn = 0L;
				long quadsSkipped = 0L;
				for (int r = 0; r < activeRegionCount; r++) {
					RenderRegion region = activeRegions[reverse ? activeRegionCount - 1 - r : r];
					int count = region.frameCmds[layerIdx];
					if (count == 0) {
						continue;
					}
					region.frameCmdStart[layerIdx] = cmdCount;
					int[] batches = region.batchCache[layerIdx];
					for (int b = 0, p = 0; b < region.batchCacheCount[layerIdx]; b++, p += 3) {
						recordLayerBatch(layerIdx, region, (cmdCount + batches[p]) * INDIRECT_CMD_BYTES, batches[p + 1], (byte) batches[p + 2]);
					}
					long[] stats = region.statCache[layerIdx];
					sectionLayers += (int) stats[0];
					quadsDrawn += stats[1];
					quadsSkipped += stats[2];
					frameFacingCulled += stats[2];
					frameFacingDrawn += stats[3];
					cmdCount += count;
				}
				preparedLayerCmds[layerIdx] = cmdCount - layerCmdStart;
				preparedLayerSectionLayers[layerIdx] = sectionLayers;
				preparedLayerQuadsDrawn[layerIdx] = quadsDrawn;
				preparedLayerQuadsSkipped[layerIdx] = quadsSkipped;
			}
			for (int r = 0; r < activeRegionCount; r++) {
				regionCacheHits += activeRegions[r].frameLayersKept;
				regionCacheMisses += activeRegions[r].frameLayersBuilt;
			}

			preparedSectionInfoCount = sectionInfoCount;
			preparedCmdCount = cmdCount;
			preparedOpaqueCmdCount = cmdCount - preparedLayerCmds[ChunkSectionLayer.TRANSLUCENT.ordinal()];

			if (sectionInfoCount > 0 && cmdCount > 0) {
				int cmdBytes = cmdCount * INDIRECT_CMD_BYTES;
				if (cmdStagingBuf.capacity() < cmdBytes) {
					cmdStagingBuf = ByteBuffer.allocateDirect(Math.max(cmdBytes, cmdStagingBuf.capacity() * 2)).order(ByteOrder.LITTLE_ENDIAN);
				}
				jobCommands = MemoryUtil.memAddress(cmdStagingBuf, 0);
				runForRegions(helpers, writeRegion);
				infoStagingBuf.limit(sectionInfoCount * CHUNK_INFO_BYTES);
				cmdStagingBuf.limit(cmdBytes);
				sectionStagingBuf.limit(gpuCulling ? sectionInfoCount * CULL_SECTION_BYTES : 0);
				preparedSlices = RegionBufferPool.getInstance().uploadFrameInfoAndCommands(
					frameNum,
					null,
					infoStagingBuf,
					sectionInfoCount * CHUNK_INFO_BYTES,
					cmdStagingBuf,
					cmdBytes,
					gpuCulling ? sectionStagingBuf : null
				);
				if (preparedSlices == null) {
					framePreparedForDispatch = false;
					return false;
				}
				if (gpuCulling) {
					setUpGpuCulling(gpuCuller, false);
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
			lastPreparedFadeMillis = fadeInMillis;
			lastPreparedSectionHash = sectionHash;
			lastPreparedCameraKey = cameraKey;
			lastPreparedOcclusionVersion = occlusionVersion;
			lastPreparedFogKey = fogKey;
			lastPreparedGpuCulling = gpuCulling;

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

	/**
	 * Hands the prepared commands to the GPU culler for this frame.
	 *
	 * @return false when it failed: the commands must be built and uploaded again
	 */
	private boolean setUpGpuCulling(GpuOcclusionCuller culler, boolean reused) {
		if (preparedSlices.sectionBuffer() == null) {
			return false;
		}
		int slots;
		synchronized (regionMapLock) {
			slots = regionSlots.length();
		}
		try {
			culler.recordFirstPass(preparedSlices.commandBuffer(), preparedSlices.chunkSectionInfosSlice().buffer(), preparedSlices.sectionBuffer(),
				preparedOpaqueCmdCount, preparedCmdCount, preparedSectionInfoCount, slots, reused);
			return true;
		} catch (Throwable t) {
			culler.onError("setting up the first pass", t);
			return false;
		}
	}

	private void addFading(SectionRenderDispatcher.RenderSection section, int infoIdx) {
		if (fadingCount >= fadingInfos.length) {
			fadingSections = java.util.Arrays.copyOf(fadingSections, fadingCount * 2);
			fadingInfos = java.util.Arrays.copyOf(fadingInfos, fadingCount * 2);
		}
		fadingSections[fadingCount] = section;
		fadingInfos[fadingCount++] = infoIdx;
	}

	private void clearFading() {
		java.util.Arrays.fill(fadingSections, 0, fadingCount, null);
		fadingCount = 0;
	}

	/**
	 * Writes how visible the sections fading in are now over what the reused info buffer holds. The game puts a
	 * barrier around every write and pass, so frames still being drawn are not disturbed.
	 */
	private void updateFading(long nowMillis, long fadeInMillis) {
		if (fadingCount == 0) {
			return;
		}
		int first = Integer.MAX_VALUE;
		int last = -1;
		int kept = 0;
		for (int i = 0; i < fadingCount; i++) {
			SectionRenderDispatcher.RenderSection section = fadingSections[i];
			int info = fadingInfos[i];
			float vis = section.getVisibility(nowMillis, fadeInMillis);
			infoStagingBuf.putFloat(info * CHUNK_INFO_BYTES + 12, vis);
			first = Math.min(first, info);
			last = Math.max(last, info);
			if (vis < 1.0f) {
				fadingSections[kept] = section;
				fadingInfos[kept++] = info;
			}
		}
		java.util.Arrays.fill(fadingSections, kept, fadingCount, null);
		fadingCount = kept;
		int offset = first * CHUNK_INFO_BYTES;
		int length = (last - first + 1) * CHUNK_INFO_BYTES;
		RenderSystem.getDevice().createCommandEncoder().writeToBuffer(
			preparedSlices.chunkSectionInfosSlice().slice(offset, length), infoStagingBuf.slice(offset, length));
		com.butter.metrics.TerrainGpuStats.getInstance().frameUploadBytes.addAndGet(length);
	}

	/** The prepared commands no longer hold what the CPU wrote; build and upload them again next frame. */
	public void discardPreparedCommands() {
		lastPreparedInputSize = -1;
	}

	/** Draws the opaque layers once more into the resumed main pass, now with the commands the visibility test wrote. */
	public void renderOpaqueAgain(RenderPass renderPass) {
		OpaqueDraw draw = opaqueDraw;
		opaqueDraw = null;
		if (draw == null) {
			return;
		}
		drawingOpaqueAgain = true;
		try {
			renderLayers(draw.layers, draw.terrainTransform, draw.sampler, renderPass, draw.blockAtlas, draw.lightmap, draw.singlePipeline, draw.multiDrawPipeline);
		} finally {
			drawingOpaqueAgain = false;
		}
	}

	/** Null when the option is off or this computer has no cores to spare. */
	private DrawListThreads helperThreads() {
		if (!ButterConfigManager.get().vulkanChunk.threadedDrawList) {
			return null;
		}
		if (!threadsAsked) {
			threadsAsked = true;
			threads = DrawListThreads.createForThisComputer();
		}
		return threads;
	}

	private void runForRegions(DrawListThreads helpers, java.util.function.IntConsumer work) {
		if (helpers != null) {
			helpers.run(work, activeRegionCount);
			return;
		}
		for (int r = 0; r < activeRegionCount; r++) {
			work.accept(r);
		}
	}

	/**
	 * Looks at the visible sections {@code from} to {@code to - 1} and writes those to be drawn, in order, from place
	 * {@code from} of the info buffer on. Runs on any thread: it changes nothing but its own piece.
	 */
	private void findSections(int piece, int from, int to) {
		ObjectArrayList<SectionRenderDispatcher.RenderSection> sections = jobSections;
		SmartTextureAnimationController animCtrl = SmartTextureAnimationController.getInstance();
		com.butter.opt.visibility.occlusion.HiZOcclusion occlusion = com.butter.opt.visibility.occlusion.HiZOcclusion.getInstance();
		boolean fogCulling = jobFogCulling;
		boolean occluding = jobOccluding;
		boolean gpuCulling = jobGpuCulling;
		long nowMillis = jobNowMillis;
		long fadeInMillis = jobFadeMillis;
		long infos = MemoryUtil.memAddress(infoStagingBuf, 0);
		long bounds = gpuCulling ? MemoryUtil.memAddress(sectionStagingBuf, 0) : 0L;
		int at = from;
		int fogTested = 0;
		int fogHidden = 0;
		int occTested = 0;
		int occHidden = 0;
		int missing = 0;
		long prevRegionKey = Long.MIN_VALUE;
		RenderRegion prevRegion = null;
		for (int i = from; i < to; i++) {
			SectionRenderDispatcher.RenderSection section = sections.get(i);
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
			int localIdx = RenderRegion.localIndex(sectionNode);
			if (region == null || region.layerFlags[localIdx] == 0) {
				SectionMesh mesh = section.getSectionMesh();
				if (mesh != null && mesh != CompiledSectionMesh.UNCOMPILED && mesh.hasRenderableLayers()) {
					missing = 1;
				}
				continue;
			}
			int ox = region.originX[localIdx];
			int oy = region.originY[localIdx];
			int oz = region.originZ[localIdx];
			if (fogCulling) {
				fogTested++;
				if (com.butter.opt.visibility.FogSectionCulling.isHidden(ox, oy, oz, region.geometryBounds[localIdx])) {
					fogHidden++;
					continue;
				}
			}
			if (occluding) {
				occTested++;
				if (occlusion.isOccluded(ox, oy, oz, region.geometryBounds[localIdx])) {
					occHidden++;
					continue;
				}
			}
			int packed = i << FOUND_INDEX_SHIFT | localIdx;
			if (animCtrl.markEntry(region.animSprites[localIdx])) {
				packed |= FOUND_ANIMATED;
			}
			float vis = fadeInMillis > 0L ? section.getVisibility(nowMillis, fadeInMillis) : 1.0f;
			if (vis < 1.0f) {
				packed |= FOUND_FADING;
			}
			long info = infos + (long) at * CHUNK_INFO_BYTES;
			MemoryUtil.memPutInt(info, ox);
			MemoryUtil.memPutInt(info + 4L, oy);
			MemoryUtil.memPutInt(info + 8L, oz);
			MemoryUtil.memPutFloat(info + 12L, vis);
			if (gpuCulling) {
				long box = region.geometryBounds[localIdx];
				long out = bounds + (long) at * CULL_SECTION_BYTES;
				MemoryUtil.memPutInt(out, (int) (box & 0x3FFFFFFFL));
				MemoryUtil.memPutInt(out + 4L, (int) (box >>> 30)); // 0 when the bounds are unknown
				MemoryUtil.memPutInt(out + 8L, region.gpuSlot * RenderRegion.REGION_VOLUME + localIdx);
				MemoryUtil.memPutInt(out + 12L, 0);
			}
			foundRegions[at] = region;
			foundSections[at++] = packed;
		}
		int pc = piece * PIECE_STRIDE;
		pieceCounts[pc] = at - from;
		pieceCounts[pc + 1] = fogTested;
		pieceCounts[pc + 2] = fogHidden;
		pieceCounts[pc + 3] = occTested;
		pieceCounts[pc + 4] = occHidden;
		pieceCounts[pc + 5] = missing;
	}

	/** Brings one region's commands up to date, layer by layer. Runs on any thread: it changes nothing but the region. */
	private void buildRegionCommands(RenderRegion region) {
		region.frameLayersKept = 0;
		region.frameLayersBuilt = 0;
		java.util.Arrays.fill(region.frameCmds, 0);
		VulkanBufferArena vArena = region.getVertexArena();
		if (vArena == null || vArena.getGpuBuffer() == null) {
			return;
		}
		VulkanBufferArena iArena = region.getCustomIndexArena();
		boolean customIndices = iArena != null && iArena.getGpuBuffer() != null;
		checkSizes(region, vArena.getTotalCapacityBytes(), iArena != null ? iArena.getTotalCapacityBytes() : 0, jobSharedQuadIndices);
		long camKey = regionCamKey(region);
		boolean sameSections = regionVisibleUnchanged(region);
		for (int layerIdx = 0; layerIdx < LAYER_COUNT; layerIdx++) {
			ChunkSectionLayer layer = LAYERS[layerIdx];
			if (region.getSubchunkCount(layer) == 0) {
				continue;
			}
			boolean reverse = layer.translucent() && jobReverseTranslucent;
			byte flags = (byte) ((facingCullActive ? 1 : 0) | (customIndices ? 2 : 0) | (reverse ? 4 : 0));
			int drawVersion = region.drawVersion;
			if (regionCacheOn && sameSections
				&& region.cacheBuild[layerIdx] >= 0L && region.cacheBuild[layerIdx] >= region.visibleSetBuild
				&& region.cacheDrawVersion[layerIdx] == drawVersion
				&& region.cacheSaneEpoch[layerIdx] == region.saneEpoch
				&& region.cacheCamKey[layerIdx] == camKey
				&& region.cacheFlags[layerIdx] == flags) {
				region.frameLayersKept++;
			} else {
				region.cacheBuild[layerIdx] = -1L;
				java.util.Arrays.fill(region.statCache[layerIdx], 0L);
				region.batchCacheCount[layerIdx] = 0;
				region.cmdCacheCount[layerIdx] = reverse
					? buildReversed(region, layerIdx, customIndices)
					: buildByIndexKind(region, layerIdx, customIndices);
				region.cacheCamKey[layerIdx] = camKey;
				region.cacheFlags[layerIdx] = flags;
				region.cacheDrawVersion[layerIdx] = drawVersion;
				region.cacheSaneEpoch[layerIdx] = region.saneEpoch;
				region.cacheBuild[layerIdx] = buildSerial;
				region.frameLayersBuilt++;
			}
			region.frameCmds[layerIdx] = region.cmdCacheCount[layerIdx];
		}
	}

	/** Writes one region's commands at their places in the list. Runs on any thread: no two regions share a place. */
	private void writeRegionCommands(RenderRegion region) {
		int[] infos = region.visibleInfoIndices;
		int infoCount = jobInfoCount;
		for (int layerIdx = 0; layerIdx < LAYER_COUNT; layerIdx++) {
			int count = region.frameCmds[layerIdx];
			if (count == 0) {
				continue;
			}
			int[] cmds = region.cmdCache[layerIdx];
			long out = jobCommands + (long) region.frameCmdStart[layerIdx] * INDIRECT_CMD_BYTES;
			for (int c = 0, p = 0; c < count; c++, p += CMD_INTS, out += INDIRECT_CMD_BYTES) {
				int info = infos[cmds[p + 3]];
				boolean sane = info >= 0 && info < infoCount;
				// VkDrawIndexedIndirectCommand: index count, instances, first index, base vertex, base instance
				MemoryUtil.memPutInt(out, sane ? cmds[p] : 0);
				MemoryUtil.memPutInt(out + 4L, 1);
				MemoryUtil.memPutInt(out + 8L, cmds[p + 1]);
				MemoryUtil.memPutInt(out + 12L, cmds[p + 2]);
				MemoryUtil.memPutInt(out + 16L, sane ? info : 0);
				if (!sane) {
					reportBadDraw("section place " + info + " of " + infoCount, region.getRegionKey(), Long.MIN_VALUE, layerIdx);
				}
			}
		}
	}

	/**
	 * Commands grouped by the kind of index buffer, so layers whose order does not matter need few draw calls instead
	 * of a new one every time the kind changes.
	 *
	 * @return the number of commands
	 */
	private int buildByIndexKind(RenderRegion region, int layerIdx, boolean customIndices) {
		int visCount = region.visibleCount;
		int layerBit = 1 << layerIdx;
		int[] rec = region.facingPacked;
		long[] stats = region.statCache[layerIdx];
		boolean hasCustomShort = false;
		boolean hasCustomInt = false;
		int count = 0;
		for (int k = 0; k < visCount; k++) {
			int localIdx = region.visibleLocalIndices[k];
			if ((region.layerFlags[localIdx] & layerBit) == 0) {
				continue;
			}
			int slot = localIdx * LAYER_COUNT + layerIdx;
			int rb = slot * RenderRegion.FACING_STRIDE;
			int idxCount = rec[rb + RenderRegion.REC_INDEX_COUNT];
			if (idxCount <= 0 || !isSane(region, slot)) {
				continue;
			}
			int mode = rec[rb + RenderRegion.REC_MODE];
			if (mode != RenderRegion.INDEX_MODE_SHARED_QUAD) {
				hasCustomShort |= mode == RenderRegion.INDEX_MODE_CUSTOM_SHORT;
				hasCustomInt |= mode == RenderRegion.INDEX_MODE_CUSTOM_INT;
				continue;
			}
			stats[0]++;
			if (facingCullActive && rec[rb + RenderRegion.REC_HAS_FACING] != 0) {
				count = addFacingGroups(region, layerIdx, localIdx, rb, count, stats);
			} else {
				stats[1] += idxCount / 6;
				count = addCommand(region, layerIdx, count, idxCount, rec[rb + RenderRegion.REC_FIRST_INDEX], rec[rb + RenderRegion.REC_BASE_VERTEX], localIdx);
			}
		}
		addBatch(region, layerIdx, 0, count, RenderRegion.INDEX_MODE_SHARED_QUAD);
		if (hasCustomShort && customIndices) {
			count = addCustomKind(region, layerIdx, RenderRegion.INDEX_MODE_CUSTOM_SHORT, count, stats);
		}
		if (hasCustomInt && customIndices) {
			count = addCustomKind(region, layerIdx, RenderRegion.INDEX_MODE_CUSTOM_INT, count, stats);
		}
		return count;
	}

	private static int addCustomKind(RenderRegion region, int layerIdx, byte kind, int count, long[] stats) {
		int start = count;
		int[] rec = region.facingPacked;
		for (int k = 0; k < region.visibleCount; k++) {
			int localIdx = region.visibleLocalIndices[k];
			if ((region.layerFlags[localIdx] & 1 << layerIdx) == 0) {
				continue;
			}
			int slot = localIdx * LAYER_COUNT + layerIdx;
			int rb = slot * RenderRegion.FACING_STRIDE;
			int idxCount = rec[rb + RenderRegion.REC_INDEX_COUNT];
			if (idxCount <= 0 || rec[rb + RenderRegion.REC_MODE] != kind || !isSane(region, slot)) {
				continue;
			}
			stats[0]++;
			stats[1] += idxCount / 6;
			count = addCommand(region, layerIdx, count, idxCount, rec[rb + RenderRegion.REC_FIRST_INDEX], rec[rb + RenderRegion.REC_BASE_VERTEX], localIdx);
		}
		addBatch(region, layerIdx, start, count - start, kind);
		return count;
	}

	/** Translucent sections the other way round: their order is kept, whatever index buffer each one uses. */
	private static int buildReversed(RenderRegion region, int layerIdx, boolean customIndices) {
		int[] rec = region.facingPacked;
		long[] stats = region.statCache[layerIdx];
		int count = 0;
		int batchStart = 0;
		int batchKind = -1;
		for (int k = region.visibleCount - 1; k >= 0; k--) {
			int localIdx = region.visibleLocalIndices[k];
			if ((region.layerFlags[localIdx] & 1 << layerIdx) == 0) {
				continue;
			}
			int slot = localIdx * LAYER_COUNT + layerIdx;
			int rb = slot * RenderRegion.FACING_STRIDE;
			int idxCount = rec[rb + RenderRegion.REC_INDEX_COUNT];
			int kind = rec[rb + RenderRegion.REC_MODE];
			if (idxCount <= 0 || (kind != RenderRegion.INDEX_MODE_SHARED_QUAD && !customIndices) || !isSane(region, slot)) {
				continue;
			}
			if (kind != batchKind) {
				addBatch(region, layerIdx, batchStart, count - batchStart, batchKind);
				batchStart = count;
				batchKind = kind;
			}
			stats[0]++;
			stats[1] += idxCount / 6;
			count = addCommand(region, layerIdx, count, idxCount, rec[rb + RenderRegion.REC_FIRST_INDEX], rec[rb + RenderRegion.REC_BASE_VERTEX], localIdx);
		}
		addBatch(region, layerIdx, batchStart, count - batchStart, batchKind);
		return count;
	}

	private static int addCommand(RenderRegion region, int layerIdx, int count, int indices, int firstIndex, int baseVertex, int localIdx) {
		int[] cmds = region.cmdCache[layerIdx];
		int p = count * CMD_INTS;
		if (cmds == null || cmds.length < p + CMD_INTS) {
			cmds = cmds == null ? new int[16 * CMD_INTS] : java.util.Arrays.copyOf(cmds, cmds.length * 2);
			region.cmdCache[layerIdx] = cmds;
		}
		cmds[p] = indices;
		cmds[p + 1] = firstIndex;
		cmds[p + 2] = baseVertex;
		cmds[p + 3] = localIdx;
		return count + 1;
	}

	private static void addBatch(RenderRegion region, int layerIdx, int start, int count, int kind) {
		if (count == 0) {
			return;
		}
		int[] batches = region.batchCache[layerIdx];
		int p = region.batchCacheCount[layerIdx]++ * 3;
		if (batches == null || batches.length < p + 3) {
			batches = batches == null ? new int[9] : java.util.Arrays.copyOf(batches, batches.length * 2);
			region.batchCache[layerIdx] = batches;
		}
		batches[p] = start;
		batches[p + 1] = count;
		batches[p + 2] = kind;
	}

	// ---- Per-region command cache (opaque/cutout pass) ----
	// When the camera crosses into a new block, every region used to be rebuilt. A region whose visible sections, draw
	// data and position relative to the camera (for facing culling) are unchanged gets the same commands; those are
	// copied from the previous build, with only each command's section info index looked up again.

	/** Serial of the full (non-reused) frame builds, to tell which regions were checked this build. */
	private long buildSerial;
	private boolean regionCacheOn;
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
	 * Adds the facing groups of one shared-quad section layer that can face the camera, merging
	 * adjacent ones into a single command. The camera is known to lie within its block, so a group
	 * is dropped only when every face in it is behind the camera wherever it is in that block.
	 *
	 * @return the number of commands so far
	 */
	private int addFacingGroups(RenderRegion region, int layerIdx, int localIdx, int pb, int count, long[] stats) {
		int[] packed = region.facingPacked;
		int mask = packed[pb + RenderRegion.FACING_MASK_AT];
		int baseVertex = packed[pb + RenderRegion.REC_BASE_VERTEX];
		// Which groups face the camera, worked out once per section: same tests vanilla-side culling relies on (camera within its block).
		int rx = camBlockX - region.originX[localIdx];
		int ry = camBlockY - region.originY[localIdx];
		int rz = camBlockZ - region.originZ[localIdx];
		int pp = pb + RenderRegion.FACING_PLANES_AT;
		int visible = 1 << QuadFacingSorter.UNASSIGNED;
		if (ry < Float.intBitsToFloat(packed[pp])) visible |= 1 << 1;
		if (ry + 1 > Float.intBitsToFloat(packed[pp + 1])) visible |= 1 << 2;
		if (rz < Float.intBitsToFloat(packed[pp + 2])) visible |= 1 << 3;
		if (rz + 1 > Float.intBitsToFloat(packed[pp + 3])) visible |= 1 << 4;
		if (rx < Float.intBitsToFloat(packed[pp + 4])) visible |= 1 << 5;
		if (rx + 1 > Float.intBitsToFloat(packed[pp + 5])) visible |= 1 << 6;

		int quadCursor = 0;
		int runStart = -1;
		int runQuads = 0;
		int culled = 0;
		// Shared quad index buffer: quad q uses indices [6q, 6q + 6), vertices offset by baseVertex.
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
					count = addCommand(region, layerIdx, count, runQuads * 6, runStart * 6, baseVertex, localIdx);
					runStart = -1;
					runQuads = 0;
				}
			}
			quadCursor += quads;
		}
		if (runStart >= 0) {
			count = addCommand(region, layerIdx, count, runQuads * 6, runStart * 6, baseVertex, localIdx);
		}
		stats[1] += quadCursor - culled;
		stats[2] += culled;
		stats[3] += quadCursor - culled;
		return count;
	}

	public long getFacingQuadsCulled() {
		return facingQuadsCulled.get();
	}

	public long getFacingQuadsDrawn() {
		return facingQuadsDrawn.get();
	}

	private static final java.util.concurrent.atomic.AtomicLong BAD_DRAWS = new java.util.concurrent.atomic.AtomicLong();

	private static void checkSizes(RenderRegion region, int vertexCap, int indexCap, int sharedQuad) {
		if (region.saneVertexCap != vertexCap || region.saneIndexCap != indexCap || region.saneSharedQuad != sharedQuad) {
			region.saneVertexCap = vertexCap;
			region.saneIndexCap = indexCap;
			region.saneSharedQuad = sharedQuad;
			region.saneEpoch = region.saneEpoch == Integer.MAX_VALUE ? 1 : region.saneEpoch + 1;
		}
	}

	/** Skips (and reports) a draw that would read outside its buffers on the GPU; checked again when it or they change. */
	private static boolean isSane(RenderRegion region, int slot) {
		int at = slot * RenderRegion.FACING_STRIDE + RenderRegion.REC_SANE_EPOCH;
		if (region.facingPacked[at] == region.saneEpoch) {
			return true;
		}
		if (region.isDrawSlotSane(slot, region.saneVertexCap, region.saneIndexCap, region.saneSharedQuad)) {
			region.facingPacked[at] = region.saneEpoch;
			return true;
		}
		reportBadDraw(String.format(java.util.Locale.ROOT,
			"draw out of bounds: %d indices from %d (mode %d), %d vertices from %d; arenas %d / %d bytes, shared quads %d",
			region.indexCount[slot], region.firstIndex[slot], region.indexMode[slot], region.vertexCount[slot],
			region.baseVertex[slot], region.saneVertexCap, region.saneIndexCap, region.saneSharedQuad),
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
			boolean dispatchPhases = api.hasActivePhaseListeners() && !drawingOpaqueAgain;
			if (!drawingOpaqueAgain && layers.length > 0 && !layers[0].translucent()) {
				opaqueDraw = new OpaqueDraw(layers, terrainTransformUBO, sampler, blockAtlas, lightmap, singlePipelineOverride, multiDrawPipelineOverride);
			}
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

			if (drawingOpaqueAgain) {
				com.butter.metrics.TerrainGpuStats.getInstance().multiDrawCalls.addAndGet(emittedBatches);
				return true;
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

	/** Room for every visible section; nothing written before is kept. */
	private void ensureStagingCapacity(int sectionCount, boolean gpuCulling) {
		int room = Math.max(1, sectionCount);
		if (infoStagingBuf.capacity() < room * CHUNK_INFO_BYTES) {
			infoStagingBuf = ByteBuffer.allocateDirect(Math.max(room * CHUNK_INFO_BYTES, infoStagingBuf.capacity() * 2)).order(ByteOrder.LITTLE_ENDIAN);
		}
		if (gpuCulling && sectionStagingBuf.capacity() < room * CULL_SECTION_BYTES) {
			sectionStagingBuf = ByteBuffer.allocateDirect(Math.max(room * CULL_SECTION_BYTES, sectionStagingBuf.capacity() * 2)).order(ByteOrder.LITTLE_ENDIAN);
		}
		infoStagingBuf.clear();
		sectionStagingBuf.clear();
		cmdStagingBuf.clear();
		if (foundSections.length < room) {
			int size = Math.max(room, foundSections.length * 2);
			foundSections = new int[size];
			foundRegions = new RenderRegion[size];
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
		GpuOcclusionCuller.getInstance().reset();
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
			regionSlots.clear();
		}
		for (int i = 0; i < activeRegionCount; i++) {
			activeRegions[i] = null;
		}
		activeRegionCount = 0;
		activeAnimatedSectionCount = 0;
		clearFading();
		java.util.Arrays.fill(foundRegions, null);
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

	/** Arguments of the frame's opaque draw, to repeat it for the second pass. */
	private record OpaqueDraw(ChunkSectionLayer[] layers, GpuBufferSlice terrainTransform, GpuSampler sampler, GpuTextureView blockAtlas,
			GpuTextureView lightmap, RenderPipeline singlePipeline, RenderPipeline multiDrawPipeline) {
	}

	private static final class BatchSlot {
		private RenderRegion region;
		private int cmdOffsetBytes;
		private int drawCount;
		private byte indexMode;
	}
}
