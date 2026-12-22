package com.butter.opt.chunk;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.RenderPhase;
import com.butter.api.vulkan.VulkanFrameContext;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.metrics.ButterDiagnostics;
import com.butter.metrics.ButterMetrics;
import com.butter.metrics.FramePhase;
import com.butter.mixin.chunk.CompiledSectionMeshAccessor;
import com.butter.mixin.chunk.RenderSectionAccessor;
import com.butter.opt.chunk.buffer.SharedQuadIndexBuffer;
import com.butter.opt.chunk.region.RenderRegion;
import com.butter.opt.chunk.buffer.RegionBufferPool;
import com.butter.opt.chunk.region.TerrainRenderRegionManager;
import com.butter.opt.pacing.FramePacingBudget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.core.SectionPos;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Sole uploader of terrain geometry while Butter owns terrain rendering.
 *
 * <p>Compiled section buffers are copied here (instead of into vanilla's uber-buffers) from
 * worker or render threads, coalesced per {@link RenderRegion}, and flushed once per frame on the
 * render thread into Butter's region arenas with a single {@link CommandEncoder}. After the
 * encoder is submitted, vanilla's own upload callbacks are run for each flushed section, which
 * flag the layers uploaded and swap the new mesh in exactly as vanilla would after its own
 * upload completed.
 */
public final class VulkanChunkUploadCoalescer {
	private static final int LAYER_COUNT = ChunkSectionLayer.values().length;
	private static final ChunkSectionLayer[] ALL_LAYERS = ChunkSectionLayer.values();
	private static final VulkanChunkUploadCoalescer INSTANCE = new VulkanChunkUploadCoalescer();

	/**
	 * What build threads hand over, in order: {@link StagedUpload}s and removed sections as {@link Long}s.
	 * No lock on purpose: a build thread stopped by the system while holding one would hold up the frame.
	 */
	private final ConcurrentLinkedQueue<Object> incoming = new ConcurrentLinkedQueue<>();
	/** Guards the pending sets below; build threads never take it. */
	private final Object lock = new Object();
	private final Long2ObjectOpenHashMap<RegionPendingBatch> pendingByRegion = new Long2ObjectOpenHashMap<>(64);
	private final LongOpenHashSet pendingRemovals = new LongOpenHashSet(64);
	/** Bytes copied into region arenas per frame at most, whatever the time budget says: it all goes through staging memory. */
	private static final long UPLOAD_BUDGET_BYTES = 32L * 1024L * 1024L;
	/** Part of a usual frame that uploading may add, and its lower limit. */
	private static final double UPLOAD_FRAME_SHARE = 0.25;
	private static final long MIN_UPLOAD_NANOS = 1_000_000L;
	private long deferredRegionPasses = 0L;
	/** Render thread: the mesh whose geometry each section currently holds in its region. */
	private final Long2ObjectOpenHashMap<CompiledSectionMesh> uploadedMeshByNode = new Long2ObjectOpenHashMap<>(4096);
	/** Callbacks for uploads that carried no geometry Butter needs (e.g. a resort for a superseded mesh). */
	private final ArrayList<Runnable> pendingOrphanCallbacks = new ArrayList<>(16);
	private final ArrayList<RegionPendingBatch> drainList = new ArrayList<>(64);
	private final LongArrayList drainRemovals = new LongArrayList(64);
	private final ArrayList<Runnable> drainCallbacks = new ArrayList<>(256);

	private final AtomicInteger frameCounter = new AtomicInteger(0);
	private final AtomicBoolean fallbackTripped = new AtomicBoolean(false);
	private volatile boolean hasPendingUploads = false;
	private volatile int lastCoalescedClusterCount = 0;
	private volatile int lastCoalescedSubchunkCount = 0;
	private long lastFlushFrame = Long.MIN_VALUE;

	private VulkanChunkUploadCoalescer() {
		ButterConfigManager.addListener(ignored -> fallbackTripped.set(false));
	}

	public static VulkanChunkUploadCoalescer getInstance() {
		return INSTANCE;
	}

	/** True while Butter owns terrain uploads (vanilla's uber-buffers receive nothing). */
	public boolean isEnabled() {
		return TerrainRenderRegionManager.getInstance().ownsTerrainUploads();
	}

	public boolean isTripped() {
		return fallbackTripped.get();
	}

	public boolean hasPendingUploads() {
		return hasPendingUploads;
	}

	/**
	 * Stages one layer of a freshly compiled section (vertices plus optional custom indices),
	 * superseding any older pending upload for the same {@code (sectionNode, layer)}. The section's
	 * vanilla upload callbacks run after the flush.
	 */
	public void stageSubchunkUpload(
		RenderSectionAccessor section,
		long sectionNode,
		ChunkSectionLayer layer,
		CompiledSectionMesh compiledMesh,
		ByteBuffer vertexBuffer,
		ByteBuffer indexBuffer
	) {
		if (layer == null || compiledMesh == null || vertexBuffer == null) {
			return;
		}
		ByteBuffer copiedVertex = null;
		ByteBuffer copiedIndex = null;
		try {
			SectionMesh.SectionDraw draw = compiledMesh.getSectionDraw(layer);
			int drawIndexCount = draw != null ? draw.indexCount() : 0;
			boolean hasCustomIndex = draw != null && draw.hasCustomIndexBuffer();
			IndexType customIndexType = draw != null ? draw.indexType() : null;

			copiedVertex = stageVertices(vertexBuffer, compiledMesh, layer);
			copiedIndex = (hasCustomIndex && indexBuffer != null) ? copyNative(indexBuffer) : null;
			StagedUpload upload = new StagedUpload(
				section,
				compiledMesh,
				layer,
				sectionNode,
				copiedVertex,
				copiedIndex,
				drawIndexCount,
				hasCustomIndex,
				customIndexType,
				compiledLayerMask(compiledMesh),
				indexBuffer != null,
				false
			);
			copiedVertex = null;
			copiedIndex = null;
			try {
				// Optional metadata: a failure here must never take the upload path down.
				upload.facing = com.butter.opt.chunk.mesh.FacingGroupsHolder.get(compiledMesh, layer);
				upload.materialIds = com.butter.opt.chunk.mesh.FacingGroupsHolder.materialIds(compiledMesh, layer);
			} catch (Throwable metaError) {
				upload.facing = null;
				upload.materialIds = null;
			}

			incoming.add(upload);
			hasPendingUploads = true;
		} catch (Throwable t) {
			MemoryUtil.memFree(copiedVertex);
			MemoryUtil.memFree(copiedIndex);
			tripFallback("stageSubchunkUpload", t);
		}
	}

	/**
	 * Stages an index-only translucent resort for the mesh currently on the section. If a newer
	 * mesh for the section is already pending, the resort is stale: its indices are dropped and
	 * only its callback runs.
	 */
	public void stageTranslucentIndexUpload(
		RenderSectionAccessor section,
		long sectionNode,
		CompiledSectionMesh compiledMesh,
		ByteBuffer indexBuffer,
		int drawIndexCount,
		IndexType customIndexType
	) {
		if (compiledMesh == null || indexBuffer == null || indexBuffer.remaining() <= 0) {
			return;
		}
		ByteBuffer copiedIndex = null;
		try {
			copiedIndex = copyNative(indexBuffer);
			StagedUpload upload = new StagedUpload(
				section,
				compiledMesh,
				ChunkSectionLayer.TRANSLUCENT,
				sectionNode,
				null,
				copiedIndex,
				Math.max(0, drawIndexCount),
				true,
				customIndexType != null ? customIndexType : IndexType.SHORT,
				compiledLayerMask(compiledMesh),
				true,
				true
			);
			copiedIndex = null;

			incoming.add(upload);
			hasPendingUploads = true;
			ButterDiagnostics.getInstance().recordTranslucentIndexUpload();
		} catch (Throwable t) {
			MemoryUtil.memFree(copiedIndex);
			tripFallback("stageTranslucentIndexUpload", t);
		}
	}

	/**
	 * Queues removal of a reset/emptied section: drops anything still pending for it and frees
	 * its region arena segments on the next flush.
	 */
	public void stageSubchunkRemoval(long sectionNode) {
		incoming.add(sectionNode);
		hasPendingUploads = true;
	}

	/** Sorts what the build threads handed over into the pending sets, in the order it came (holding the lock). */
	private void takeIncoming() {
		for (Object next = incoming.poll(); next != null; next = incoming.poll()) {
			if (next instanceof StagedUpload upload) {
				long regionKey = RenderRegion.regionKeyForSection(upload.sectionNode);
				RegionPendingBatch batch = pendingByRegion.get(regionKey);
				if (batch == null) {
					batch = new RegionPendingBatch(regionKey);
					pendingByRegion.put(regionKey, batch);
				}
				if (upload.resort) {
					StagedUpload orphan = batch.putResort(upload);
					if (orphan != null) {
						pendingOrphanCallbacks.add(orphan::runCallbacks);
					}
				} else {
					pendingRemovals.remove(upload.sectionNode);
					batch.putFullUpload(upload);
				}
			} else {
				long sectionNode = (Long) next;
				long regionKey = RenderRegion.regionKeyForSection(sectionNode);
				RegionPendingBatch batch = pendingByRegion.get(regionKey);
				if (batch != null) {
					batch.removeSection(sectionNode);
					if (batch.isEmpty()) {
						pendingByRegion.remove(regionKey);
					}
				}
				pendingRemovals.add(sectionNode);
			}
		}
	}

	/**
	 * Flushes staged uploads at most once per frame, right before the frame's terrain draw
	 * commands are built. Region arenas must not change between building the indirect commands
	 * and executing the draws; vanilla runs {@code uploadTerrainBuffersToGpu} in between, so
	 * flushing there would leave this frame's commands pointing at freed or moved segments.
	 */
	public void flushBeforeFramePrepare() {
		long frame = FramePacingBudget.getInstance().getFrameNumber();
		if (frame == lastFlushFrame) {
			return;
		}
		lastFlushFrame = frame;
		if (!hasPendingUploads) {
			runIdleDefragment(frame);
			return;
		}
		if (!isEnabled()) {
			// Staged by a worker right as ownership moved to vanilla; every section is being
			// rebuilt for vanilla, so these are stale.
			dropPending();
			return;
		}
		long start = System.nanoTime();
		long phase = ButterMetrics.getInstance().phaseStart();
		Minecraft mc = Minecraft.getInstance();
		Vec3 cam = (mc != null && mc.gameRenderer != null && mc.gameRenderer.mainCamera() != null)
			? mc.gameRenderer.mainCamera().position()
			: null;
		endGpuUploadPass(beginGpuUploadPass(cam));
		FramePacingBudget.getInstance().recordMeshUploadNanos(System.nanoTime() - start);
		ButterMetrics.getInstance().phaseEnd(FramePhase.TERRAIN_UPLOAD, phase);
	}

	/** Render-thread time a frame may spend moving segments to close arena gaps. */
	private static final long DEFRAG_BUDGET_NANOS = 250_000L;

	/** On frames with nothing to upload, close arena gaps a little at a time (every 4th frame). */
	private void runIdleDefragment(long frame) {
		if (idleDefragDisabled || (frame & 3L) != 0L || !isEnabled() || !TerrainRenderRegionManager.getInstance().ownsTerrainUploads()) {
			return;
		}
		try {
			if (RegionBufferPool.getInstance().runIdleDefragment(DEFRAG_BUDGET_NANOS) > 0) {
				// moved segments have new base vertices: rebuild the draw commands
				TerrainRenderRegionManager.getInstance().notifyRegionsUploaded();
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Arena defragmentation failed; it stays off for this session.", t);
			idleDefragDisabled = true;
		}
	}

	private volatile boolean idleDefragDisabled;

	private CoalescedFlushContext beginGpuUploadPass(Vec3 cameraPosition) {
		try {
			drainList.clear();
			drainRemovals.clear();
			drainCallbacks.clear();
			synchronized (lock) {
				// Before emptying the queue: whatever comes in after this is seen next frame.
				hasPendingUploads = false;
				takeIncoming();
				for (RegionPendingBatch batch : pendingByRegion.values()) {
					if (batch != null && !batch.isEmpty()) {
						drainList.add(batch);
					}
				}
				if (!pendingByRegion.isEmpty()) {
					int usedRegions = pendingByRegion.size();
					pendingByRegion.clear();
					pendingByRegion.trim(Math.max(64, usedRegions * 2));
				}
				for (long node : pendingRemovals) {
					drainRemovals.add(node);
				}
				if (!pendingRemovals.isEmpty()) {
					// clear() keeps the table at its peak size, and iterating or clearing it scans all of
					// it: after one burst (teleport, world load) every frame paid for the burst. Shrink it
					// back to what this frame used.
					int used = pendingRemovals.size();
					pendingRemovals.clear();
					pendingRemovals.trim(Math.max(64, used * 2));
				}
				drainCallbacks.addAll(pendingOrphanCallbacks);
				pendingOrphanCallbacks.clear();
			}

			TerrainRenderRegionManager regionManager = TerrainRenderRegionManager.getInstance();
			for (int i = 0, rSize = drainRemovals.size(); i < rSize; i++) {
				regionManager.removeSubchunk(drainRemovals.getLong(i));
				uploadedMeshByNode.remove(drainRemovals.getLong(i));
			}
			drainRemovals.clear();

			if (drainList.isEmpty()) {
				regionManager.notifyRegionsUploaded();
				runDrainCallbacks();
				return null;
			}

			if (cameraPosition != null && drainList.size() > 1) {
				drainList.sort(Comparator.comparingDouble(b -> b.distanceSqTo(cameraPosition)));
			}
			deferOverBudget();

			GpuDevice device = RenderSystem.tryGetDevice();
			if (device == null) {
				// Keep the meshes moving even without a device; nothing can be drawn anyway.
				collectAndFreeDrained();
				runDrainCallbacks();
				return null;
			}

			int maxSharedQuadIndices = 0;
			int subchunkUploads = 0;
			boolean[] touchedLayers = new boolean[LAYER_COUNT];
			for (int i = 0, n = drainList.size(); i < n; i++) {
				RegionPendingBatch batch = drainList.get(i);
				for (int l = 0; l < LAYER_COUNT; l++) {
					Long2ObjectOpenHashMap<StagedUpload> layerMap = batch.layers[l];
					if (layerMap.isEmpty()) {
						continue;
					}
					for (StagedUpload up : layerMap.values()) {
						if (!up.hasCustomIndex && up.drawIndexCount > maxSharedQuadIndices) {
							maxSharedQuadIndices = up.drawIndexCount;
						}
					}
				}
			}

			CommandEncoder encoder = device.createCommandEncoder();
			if (maxSharedQuadIndices > 0) {
				SharedQuadIndexBuffer.getInstance().ensureCapacity(maxSharedQuadIndices, encoder);
			}

			ButterVulkanApi geometryApi = ButterVulkanApi.getInstance();
			long uploadStart = System.nanoTime();
			long budget = uploadBudgetNanos();
			// The list gets shorter when the time is up.
			for (int i = 0; i < drainList.size(); i++) {
				if (i > 0 && System.nanoTime() - uploadStart > budget) {
					deferFrom(i);
					break;
				}
				RegionPendingBatch batch = drainList.get(i);
				RenderRegion region = regionManager.getOrCreateRegion(batch.regionKey);
				for (int l = 0; l < LAYER_COUNT; l++) {
					Long2ObjectOpenHashMap<StagedUpload> layerMap = batch.layers[l];
					if (layerMap.isEmpty()) {
						continue;
					}
					ChunkSectionLayer layer = ALL_LAYERS[l];
					touchedLayers[l] = true;
					for (StagedUpload up : layerMap.values()) {
						subchunkUploads++;
						if (isStale(up)) {
							// Sorted indices of a mesh that is no longer in the region, or a mesh closed
							// since it was staged: uploading it would corrupt or resurrect geometry.
							up.free();
							drainCallbacks.add(up::runCallbacks);
							continue;
						}
						if (up.vertexPayload != null) {
							uploadedMeshByNode.put(up.sectionNode, up.mesh);
							region.geometryBounds[RenderRegion.localIndex(up.sectionNode)] =
								com.butter.opt.chunk.mesh.FacingGroupsHolder.geometryBounds(up.mesh);
						}
						try {
							region.uploadSectionLayer(
								encoder,
								up.sectionNode,
								layer,
								up.vertexPayload,
								up.indexPayload,
								up.drawIndexCount,
								up.hasCustomIndex,
								up.customIndexType,
								up.compiledLayerMask,
								up.facing
							);
							if (up.vertexPayload != null && geometryApi.hasSectionGeometryListeners()) {
								int gSlot = RenderRegion.localIndex(up.sectionNode) * RenderRegion.LAYER_COUNT + layer.ordinal();
								geometryApi.notifySectionLayerUploaded(up.sectionNode, layer, region.getRegionKey(),
									region.baseVertex[gSlot], region.vertexCount[gSlot], up.materialIds);
							}
						} finally {
							// writeToBuffer copies into the encoder's own staging memory,
							// so the payload can be released as soon as the call returns.
							up.free();
							drainCallbacks.add(up::runCallbacks);
						}
					}
				}
			}

			// A few budgeted defragmentation moves ride along with the uploads. The Vulkan backend puts a
			// full memory barrier after every buffer write and copy, so a move that reads a segment this
			// encoder just wrote sees the new data.
			RegionBufferPool.getInstance().runBudgetedDefragment(encoder, DEFRAG_BUDGET_NANOS);
			// Goes out with the frame's own submit: an extra one would wait for the GPU.

			lastCoalescedClusterCount = drainList.size();
			lastCoalescedSubchunkCount = subchunkUploads;
			drainList.clear();
			regionManager.notifyRegionsUploaded();
			// Geometry is recorded ahead of any draw: now let vanilla flag the layers uploaded and swap meshes in.
			runDrainCallbacks();

			if (regionManager.isPhaseDispatchActive()
				|| !ButterVulkanApi.getInstance().hasActivePhaseListeners()) {
				return null;
			}

			VulkanFrameContext frameContext = buildFrameContext(cameraPosition);
			ButterVulkanApi api = ButterVulkanApi.getInstance();
			List<RenderPhase> dispatchedPhases = new ArrayList<>(LAYER_COUNT);
			for (int l = 0; l < LAYER_COUNT; l++) {
				if (touchedLayers[l]) {
					RenderPhase phase = toRenderPhase(ALL_LAYERS[l]);
					api.dispatchBeforePhase(phase, frameContext);
					dispatchedPhases.add(phase);
				}
			}
			return dispatchedPhases.isEmpty() ? null : new CoalescedFlushContext(frameContext, dispatchedPhases);
		} catch (Throwable t) {
			collectAndFreeDrained();
			drainRemovals.clear();
			drainCallbacks.clear();
			tripFallback("beginGpuUploadPass", t);
			return null;
		}
	}

	private void endGpuUploadPass(CoalescedFlushContext context) {
		if (context == null) {
			return;
		}
		try {
			ButterVulkanApi api = ButterVulkanApi.getInstance();
			List<RenderPhase> phases = context.dispatchedPhases();
			for (int i = phases.size() - 1; i >= 0; i--) {
				api.dispatchAfterPhase(phases.get(i), context.frameContext());
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Terrain upload phase callback failed.", t);
		}
	}

	/**
	 * Keeps the nearest regions in this frame's pass up to {@link #UPLOAD_BUDGET_BYTES} and puts the
	 * rest back in the pending set. Without this a full rebuild (world join, ownership change,
	 * render distance change) copies every section into the arenas in a single frame.
	 */
	private void deferOverBudget() {
		long bytes = 0L;
		int keep = drainList.size();
		for (int i = 0, n = drainList.size(); i < n; i++) {
			bytes += drainList.get(i).payloadBytes();
			if (bytes > UPLOAD_BUDGET_BYTES && i > 0) {
				keep = i;
				break;
			}
		}
		if (keep < drainList.size()) {
			deferFrom(keep);
		}
	}

	/**
	 * Time this frame may spend uploading: a quarter of a usual frame, so a burst of finished meshes (many reused
	 * at once, a reload) is spread over a few frames instead of holding one up. At least one region goes per frame.
	 */
	private static long uploadBudgetNanos() {
		FramePacingBudget pacing = FramePacingBudget.getInstance();
		long most = pacing.getMaxMeshUploadNanos();
		return pacing.isEnabled()
			? Math.clamp((long) (pacing.getSmoothedFrameMs() * 1_000_000.0 * UPLOAD_FRAME_SHARE), MIN_UPLOAD_NANOS, most)
			: most;
	}

	/** Puts the regions from this place in the list on back in the pending set, for the next frame. */
	private void deferFrom(int keep) {
		synchronized (lock) {
			for (int i = drainList.size() - 1; i >= keep; i--) {
				RegionPendingBatch deferred = drainList.remove(i);
				RegionPendingBatch newer = pendingByRegion.get(deferred.regionKey);
				if (newer == null) {
					pendingByRegion.put(deferred.regionKey, deferred);
				} else {
					newer.absorbOlder(deferred);
				}
			}
			hasPendingUploads = true;
		}
		deferredRegionPasses++;
	}

	public long getDeferredRegionPasses() {
		return deferredRegionPasses;
	}

	private boolean isStale(StagedUpload up) {
		if (up.isMeshClosed()) {
			return true;
		}
		return up.vertexPayload == null && uploadedMeshByNode.get(up.sectionNode) != up.mesh;
	}

	private void runDrainCallbacks() {
		for (int i = 0, n = drainCallbacks.size(); i < n; i++) {
			try {
				drainCallbacks.get(i).run();
			} catch (Throwable t) {
				ButterClientMod.LOGGER.warn("[Butter] Section upload callback failed.", t);
			}
		}
		drainCallbacks.clear();
	}

	/** Full reset (dispose / world change): drops pending work and clears a tripped fallback. */
	public void reset() {
		dropPending();
		lastCoalescedClusterCount = 0;
		lastCoalescedSubchunkCount = 0;
		fallbackTripped.set(false);
	}

	/**
	 * Drops all pending uploads, removals and callbacks. Used when terrain ownership changes, where
	 * every section is rebuilt anyway; keeps the fallback flag so a trip can't re-enable itself.
	 */
	public void dropPending() {
		synchronized (lock) {
			hasPendingUploads = false;
			takeIncoming();
			for (RegionPendingBatch batch : pendingByRegion.values()) {
				if (batch != null) {
					batch.freeAll(null);
				}
			}
			pendingByRegion.clear();
			pendingRemovals.clear();
			pendingOrphanCallbacks.clear();
		}
		drainList.clear();
		drainRemovals.clear();
		drainCallbacks.clear();
		uploadedMeshByNode.clear();
	}

	public int getLastCoalescedClusterCount() {
		return lastCoalescedClusterCount;
	}

	public int getLastCoalescedSubchunkCount() {
		return lastCoalescedSubchunkCount;
	}

	private void collectAndFreeDrained() {
		for (int i = 0, n = drainList.size(); i < n; i++) {
			drainList.get(i).freeAll(drainCallbacks);
		}
		drainList.clear();
	}

	private static byte compiledLayerMask(CompiledSectionMesh compiledMesh) {
		byte mask = 0;
		for (int i = 0; i < LAYER_COUNT; i++) {
			if (!compiledMesh.isEmpty(ALL_LAYERS[i])) {
				mask |= (byte) (1 << i);
			}
		}
		return mask;
	}

	/**
	 * Copies one layer's vertices in the layout Butter's regions currently use: the compact prefix
	 * of a mesh the worker already converted, otherwise a conversion (or a plain copy) made here.
	 */
	private static ByteBuffer stageVertices(ByteBuffer src, CompiledSectionMesh compiledMesh, ChunkSectionLayer layer) {
		boolean meshCompact = com.butter.opt.chunk.mesh.FacingGroupsHolder.isCompact(compiledMesh, layer);
		if (!meshCompact && !com.butter.opt.chunk.vertex.CompactTerrainCodec.isActive()) {
			return copyNative(src);
		}
		return com.butter.opt.chunk.vertex.CompactTerrainCodec.stageCopy(src, meshCompact);
	}

	private static ByteBuffer copyNative(ByteBuffer src) {
		if (src == null) {
			return null;
		}
		ByteBuffer dup = src.duplicate();
		int len = dup.remaining();
		if (len <= 0) {
			return null;
		}
		// Explicit native allocation, freed right after the GPU flush, instead of allocateDirect,
		// whose memory is only reclaimed by GC and stalls under heavy chunk churn.
		ByteBuffer dst = MemoryUtil.memAlloc(len);
		dst.put(dup);
		dst.flip();
		return dst;
	}

	private VulkanFrameContext buildFrameContext(Vec3 cameraPosition) {
		Minecraft mc = Minecraft.getInstance();
		VulkanFrameContext.Builder builder = VulkanFrameContext.builder()
			.frameIndex(frameCounter.incrementAndGet())
			.frameTimeCounterSeconds((System.nanoTime() & 0xFFFFFFFFL) / 1_000_000_000.0f);

		if (cameraPosition != null) {
			builder.cameraPosition(cameraPosition.x, cameraPosition.y, cameraPosition.z);
		}
		if (mc != null && mc.level != null) {
			builder.worldTimeTicks(mc.level.getGameTime());
			builder.dimensionId(mc.level.dimension().identifier().toString());
			builder.rainStrength(mc.level.getRainLevel(1.0f));
		}
		if (mc != null && mc.getWindow() != null) {
			builder.viewport(mc.getWindow().getWidth(), mc.getWindow().getHeight());
		}
		return builder.build();
	}

	private static RenderPhase toRenderPhase(ChunkSectionLayer layer) {
		return switch (layer) {
			case SOLID -> RenderPhase.TERRAIN_SOLID;
			case CUTOUT -> RenderPhase.TERRAIN_CUTOUT;
			case TRANSLUCENT -> RenderPhase.TERRAIN_TRANSLUCENT;
		};
	}

	private void tripFallback(String stage, Throwable error) {
		RegionBufferPool.getInstance().logMemory("upload fallback");
		if (fallbackTripped.compareAndSet(false, true)) {
			ButterClientMod.LOGGER.warn(
				"[Butter] VulkanChunkUploadCoalescer tripped; terrain uploads go back to vanilla at {}: {}",
				stage,
				error != null ? error.getMessage() : "unknown error",
				error
			);
		}
	}

	public record CoalescedFlushContext(
		VulkanFrameContext frameContext,
		List<RenderPhase> dispatchedPhases
	) {
	}

	private static final class RegionPendingBatch {
		private final long regionKey;
		private final double centerX;
		private final double centerY;
		private final double centerZ;
		@SuppressWarnings("unchecked")
		private final Long2ObjectOpenHashMap<StagedUpload>[] layers = new Long2ObjectOpenHashMap[LAYER_COUNT];

		private RegionPendingBatch(long regionKey) {
			this.regionKey = regionKey;
			this.centerX = (SectionPos.x(regionKey) * RenderRegion.REGION_WIDTH * 16.0) + (RenderRegion.REGION_WIDTH * 8.0);
			this.centerY = (SectionPos.y(regionKey) * RenderRegion.REGION_HEIGHT * 16.0) + (RenderRegion.REGION_HEIGHT * 8.0);
			this.centerZ = (SectionPos.z(regionKey) * RenderRegion.REGION_DEPTH * 16.0) + (RenderRegion.REGION_DEPTH * 8.0);
			for (int i = 0; i < LAYER_COUNT; i++) {
				this.layers[i] = new Long2ObjectOpenHashMap<>(16);
			}
		}

		/** A newer compile replaces whatever was pending for the layer; the older mesh is abandoned. */
		private void putFullUpload(StagedUpload upload) {
			int layerIdx = upload.layer.ordinal();
			// Layers still pending from an older mesh of this section must not be flushed after
			// (or alongside) the new mesh, or stale geometry would be re-uploaded.
			for (int i = 0; i < LAYER_COUNT; i++) {
				if (i == layerIdx) {
					continue;
				}
				StagedUpload other = layers[i].get(upload.sectionNode);
				if (other != null && other.mesh != upload.mesh) {
					layers[i].remove(upload.sectionNode);
					other.free();
				}
			}
			StagedUpload previous = layers[layerIdx].put(upload.sectionNode, upload);
			if (previous != null) {
				previous.free();
			}
		}

		/**
		 * Applies a resort. Returns an upload whose indices were discarded but whose callback must
		 * still run (resort for a mesh that is no longer the pending one), or {@code null}.
		 */
		private StagedUpload putResort(StagedUpload resort) {
			Long2ObjectOpenHashMap<StagedUpload> map = layers[resort.layer.ordinal()];
			StagedUpload existing = map.get(resort.sectionNode);
			if (existing == null) {
				map.put(resort.sectionNode, resort);
				return null;
			}
			if (existing.mesh != resort.mesh) {
				// The pending upload is a newer mesh: these sorted indices belong to the old one.
				resort.free();
				return resort;
			}
			// Same mesh: newest sort wins. A full upload keeps its vertices and vertex callback.
			MemoryUtil.memFree(existing.indexPayload);
			existing.indexPayload = resort.indexPayload;
			existing.drawIndexCount = resort.drawIndexCount;
			existing.hasCustomIndex = true;
			existing.customIndexType = resort.customIndexType;
			existing.hasIndexCallback = true;
			resort.indexPayload = null;
			return null;
		}

		private long payloadBytes() {
			long total = 0L;
			for (int i = 0; i < LAYER_COUNT; i++) {
				for (StagedUpload up : layers[i].values()) {
					if (up.vertexPayload != null) {
						total += up.vertexPayload.remaining();
					}
					if (up.indexPayload != null) {
						total += up.indexPayload.remaining();
					}
				}
			}
			return total;
		}

		/** Takes back uploads deferred by the budget; anything staged since for the same section wins. */
		private void absorbOlder(RegionPendingBatch older) {
			for (int i = 0; i < LAYER_COUNT; i++) {
				for (StagedUpload up : older.layers[i].values()) {
					boolean superseded = false;
					for (int l = 0; l < LAYER_COUNT && !superseded; l++) {
						StagedUpload other = layers[l].get(up.sectionNode);
						// A newer mesh replaces the deferred one entirely.
						superseded = other != null && other.mesh != up.mesh;
					}
					StagedUpload same = layers[i].get(up.sectionNode);
					if (superseded || (same != null && same.vertexPayload != null)) {
						up.free();
					} else if (same != null) {
						// Same mesh, newer sort staged while this was deferred: keep the vertices,
						// take the newer indices.
						MemoryUtil.memFree(up.indexPayload);
						up.indexPayload = same.indexPayload;
						up.drawIndexCount = same.drawIndexCount;
						up.hasCustomIndex = true;
						up.customIndexType = same.customIndexType;
						up.hasIndexCallback = true;
						same.indexPayload = null;
						layers[i].put(up.sectionNode, up);
					} else {
						layers[i].put(up.sectionNode, up);
					}
				}
				older.layers[i].clear();
			}
		}

		private void removeSection(long sectionNode) {
			for (int i = 0; i < LAYER_COUNT; i++) {
				StagedUpload removed = layers[i].remove(sectionNode);
				if (removed != null) {
					removed.free();
				}
			}
		}

		/** Frees every payload; when {@code callbacksOut} is given, their callbacks are collected into it. */
		private void freeAll(List<Runnable> callbacksOut) {
			for (int i = 0; i < LAYER_COUNT; i++) {
				for (StagedUpload up : layers[i].values()) {
					up.free();
					if (callbacksOut != null) {
						callbacksOut.add(up::runCallbacks);
					}
				}
				layers[i].clear();
			}
		}

		private boolean isEmpty() {
			for (int i = 0; i < LAYER_COUNT; i++) {
				if (!layers[i].isEmpty()) {
					return false;
				}
			}
			return true;
		}

		private double distanceSqTo(Vec3 pos) {
			double dx = centerX - pos.x;
			double dy = centerY - pos.y;
			double dz = centerZ - pos.z;
			return dx * dx + dy * dy + dz * dz;
		}
	}

	private static final class StagedUpload {
		private final RenderSectionAccessor section;
		private final CompiledSectionMesh mesh;
		private final ChunkSectionLayer layer;
		private final long sectionNode;
		private final byte compiledLayerMask;
		/** Vanilla runs the vertex callback only when it received vertices. */
		private final boolean hasVertexCallback;
		private ByteBuffer vertexPayload;
		private ByteBuffer indexPayload;
		private int drawIndexCount;
		private boolean hasCustomIndex;
		private IndexType customIndexType;
		/** Vanilla runs the index callback only when it received an index buffer. */
		private boolean hasIndexCallback;
		/** New order of the quads of a mesh already uploaded, without vertices. */
		private final boolean resort;
		/** Quad groups by facing for opaque/cutout layers, or null (drawn as one range). */
		private com.butter.opt.chunk.mesh.QuadFacingSorter.Groups facing;
		/** Per-quad material IDs for shader backends, or null. */
		private int[] materialIds;

		private StagedUpload(
			RenderSectionAccessor section,
			CompiledSectionMesh mesh,
			ChunkSectionLayer layer,
			long sectionNode,
			ByteBuffer vertexPayload,
			ByteBuffer indexPayload,
			int drawIndexCount,
			boolean hasCustomIndex,
			IndexType customIndexType,
			byte compiledLayerMask,
			boolean hasIndexCallback,
			boolean resort
		) {
			this.resort = resort;
			this.section = section;
			this.mesh = mesh;
			this.layer = layer;
			this.sectionNode = sectionNode;
			this.vertexPayload = vertexPayload;
			this.indexPayload = indexPayload;
			this.drawIndexCount = drawIndexCount;
			this.hasCustomIndex = hasCustomIndex;
			this.customIndexType = customIndexType;
			this.compiledLayerMask = compiledLayerMask;
			this.hasVertexCallback = vertexPayload != null;
			this.hasIndexCallback = hasIndexCallback;
		}

		/** Same callbacks, same order and same flags vanilla's uber-buffer upload would run. */
		private void runCallbacks() {
			if (section == null || mesh == null || isMeshClosed()) {
				return;
			}
			if (hasVertexCallback) {
				section.butter$vertexBufferUploadCallback(mesh, layer);
			}
			if (hasIndexCallback) {
				section.butter$indexBufferUploadCallback(mesh, layer, !hasVertexCallback);
			}
		}

		/** {@code CompiledSectionMesh.close()} clears the upload flag maps; vanilla callbacks would then throw. */
		private boolean isMeshClosed() {
			if (mesh == null) {
				return true;
			}
			Map<ChunkSectionLayer, ?> flags = ((CompiledSectionMeshAccessor) (Object) mesh).butter$getVertexBufferUploaded();
			return flags == null || !flags.containsKey(layer);
		}

		/** Releases the native copies; safe to call more than once. */
		private void free() {
			MemoryUtil.memFree(vertexPayload);
			MemoryUtil.memFree(indexPayload);
			vertexPayload = null;
			indexPayload = null;
		}
	}
}
