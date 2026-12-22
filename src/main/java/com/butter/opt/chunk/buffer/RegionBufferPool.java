package com.butter.opt.chunk.buffer;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.metrics.ButterDiagnostics;
import com.butter.opt.chunk.region.RenderRegion;
import com.butter.opt.modpack.ModCompatDetector;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import net.minecraft.core.SectionPos;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates per-region Vulkan GPU vertex/custom-index {@link VulkanBufferArena}s,
 * a persistent 3-frame GPU ring buffer for {@code ChunkSectionInfo} and
 * {@code VkDrawIndexedIndirectCommand} submissions, and 3-frame deferred buffer disposal
 * without touching {@code VkInstance}, {@code VkDevice}, queues, or swapchain initialization.
 */
public final class RegionBufferPool {
	private static final int RING_SLOTS = 3;
	// The Vulkan backend itself destroys a closed buffer only after the GPU is done with it; one frame
	// of extra delay is enough here and gives VRAM back sooner.
	private static final int DEFER_FRAMES = 1;
	private static final long MEMORY_LOG_STEP_BYTES = 256L * 1024L * 1024L;
	private static final int REGION_VERTEX_INITIAL_BYTES = 512 * 1024;
	private static final int REGION_VERTEX_MAX_BYTES = 128 * 1024 * 1024; // sole owner of terrain: no vanilla fallback, so leave headroom (grows on demand)
	private static final int REGION_INDEX_INITIAL_BYTES = 128 * 1024;
	private static final int REGION_INDEX_MAX_BYTES = 32 * 1024 * 1024;
	private static final int RING_INITIAL_INFO_BYTES = 64 * 1024;
	private static final int RING_INITIAL_CMD_BYTES = 128 * 1024;

	/** A region counts as settled after this many looks, one a second, with no allocation or free. */
	private static final int SETTLED_LOOKS = 5;
	private long lastSizeLookNanos;
	private static final RegionBufferPool INSTANCE = new RegionBufferPool();
	private final RegionSizeLearner sizeLearner = new RegionSizeLearner();

	private final List<RenderRegion> trackedRegions = new ArrayList<>(128);
	private final List<DeferredCloseEntry> deferredCloses = new ArrayList<>(32);
	private final Object deferredLock = new Object();

	private final GpuBuffer[] infoRingBuffers = new GpuBuffer[RING_SLOTS];
	private final int[] infoRingCapacities = new int[RING_SLOTS];
	private final GpuBuffer[] cmdRingBuffers = new GpuBuffer[RING_SLOTS];
	private final int[] cmdRingCapacities = new int[RING_SLOTS];
	private final GpuBuffer[] sectionRingBuffers = new GpuBuffer[RING_SLOTS];
	private final int[] sectionRingCapacities = new int[RING_SLOTS];
	private final AtomicBoolean fallbackTripped = new AtomicBoolean(false);

	private long currentFrameNumber = 0L;
	private int defragCursor = 0;

	private RegionBufferPool() {
		ButterConfigManager.addListener(ignored -> fallbackTripped.set(false));
	}

	public static RegionBufferPool getInstance() {
		return INSTANCE;
	}

	public boolean isEnabled() {
		if (fallbackTripped.get() || ModCompatDetector.getInstance().shouldYieldTerrainRendererToExternal()) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		return config.general.modEnabled
			&& config.vulkanChunk.vulkanPipelineEnabled
			&& config.vulkanChunk.optimizeChunkMeshUploads;
	}

	public VulkanBufferArena createVertexArena(long regionKey, int vertexStrideBytes) {
		boolean learn = learnedSizes();
		int regionY = SectionPos.y(regionKey);
		VulkanBufferArena arena = new VulkanBufferArena(
			"Butter RegionVertex #" + regionKey,
			GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_COPY_SRC,
			Math.max(4, vertexStrideBytes),
			learn ? sizeLearner.startBytes(regionY, REGION_VERTEX_INITIAL_BYTES) : REGION_VERTEX_INITIAL_BYTES,
			REGION_VERTEX_MAX_BYTES
		);
		if (learn) {
			arena.setSlowGrowFromBytes(sizeLearner.typicalBytes(regionY));
		}
		return arena;
	}

	private static boolean learnedSizes() {
		return ButterConfigManager.get().vulkanChunk.learnedRegionSizes;
	}

	/**
	 * Reports a region's vertex use to the size learner once it settled: no allocation or free for
	 * {@link #SETTLED_LOOKS} seconds, or when the region goes away. Regions at the edge of the view settle part-filled, which only makes
	 * the learned start smaller.
	 */
	private void sampleRegionSizes() {
		synchronized (trackedRegions) {
			for (int i = 0, n = trackedRegions.size(); i < n; i++) {
				RenderRegion region = trackedRegions.get(i);
				VulkanBufferArena arena = region.getVertexArena();
				if (arena == null || arena.sampled) {
					continue;
				}
				int changes = arena.getChangeCount();
				arena.quietLooks = changes == arena.seenChanges ? arena.quietLooks + 1 : 0;
				arena.seenChanges = changes;
				int peak = arena.getPeakUsedBytes();
				if (peak > 0 && arena.quietLooks >= SETTLED_LOOKS) {
					sizeLearner.record(region.getRegionY(), peak);
					arena.sampled = true;
					arena.markSettled();
				}
			}
		}
	}

	private void sampleOnRelease(RenderRegion region) {
		VulkanBufferArena arena = region.getVertexArena();
		if (arena != null && !arena.sampled && learnedSizes()) {
			arena.sampled = true;
			sizeLearner.record(region.getRegionY(), arena.getPeakUsedBytes());
		}
	}

	public VulkanBufferArena createCustomIndexArena(long regionKey) {
		return new VulkanBufferArena(
			"Butter RegionIndex #" + regionKey,
			GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_COPY_SRC,
			4,
			REGION_INDEX_INITIAL_BYTES,
			REGION_INDEX_MAX_BYTES
		);
	}

	public void registerRegion(RenderRegion region) {
		if (region != null) {
			synchronized (trackedRegions) {
				if (!trackedRegions.contains(region)) {
					trackedRegions.add(region);
				}
			}
		}
	}

	public void unregisterRegion(RenderRegion region, boolean immediateClose) {
		if (region != null) {
			synchronized (trackedRegions) {
				trackedRegions.remove(region);
			}
			sampleOnRelease(region);
			region.releaseGpuArenas(immediateClose);
		}
	}

	/** Lets go of a region while all of them go, so its size, maybe half built, teaches nothing. */
	public void dropRegion(RenderRegion region) {
		synchronized (trackedRegions) {
			trackedRegions.remove(region);
		}
		region.releaseGpuArenas(true);
	}

	public void beginFrame(long frameNumber) {
		this.currentFrameNumber = frameNumber;
		flushDeferredCloses(frameNumber);
		long now = System.nanoTime();
		if (now - lastSizeLookNanos >= 1_000_000_000L) {
			lastSizeLookNanos = now;
			if (learnedSizes()) {
				sampleRegionSizes();
			}
		}
		if ((frameNumber % 120L) == 0L) {
			long allocated = getAllocatedBytes();
			if (allocated >= lastLoggedBytes + MEMORY_LOG_STEP_BYTES || allocated + 2 * MEMORY_LOG_STEP_BYTES <= lastLoggedBytes) {
				lastLoggedBytes = allocated;
				logMemory("grew or shrank");
			}
		}
	}

	public void deferBufferClose(GpuBuffer buffer) {
		if (buffer == null || buffer.isClosed()) {
			return;
		}
		synchronized (deferredLock) {
			deferredCloses.add(new DeferredCloseEntry(buffer, currentFrameNumber + DEFER_FRAMES));
		}
	}

	public void flushDeferredCloses(long frameNumber) {
		synchronized (deferredLock) {
			if (deferredCloses.isEmpty()) {
				return;
			}
			for (int i = deferredCloses.size() - 1; i >= 0; i--) {
				DeferredCloseEntry entry = deferredCloses.get(i);
				if (frameNumber >= entry.closeAfterFrame) {
					deferredCloses.remove(i);
					if (!entry.buffer.isClosed()) {
						try {
							entry.buffer.close();
						} catch (Throwable t) {
							ButterClientMod.LOGGER.warn("[Butter] Deferred GPU buffer close failed.", t);
						}
					}
				}
			}
		}
	}

	/**
	 * Uploads the current frame's {@code ChunkSectionInfo} array and {@code VkDrawIndexedIndirectCommand}
	 * array into the 3-slot persistent GPU ring buffer, returning their bound {@link GpuBufferSlice}s.
	 */
	public FrameUploadSlices uploadFrameInfoAndCommands(
		long frameNumber,
		CommandEncoder encoder,
		ByteBuffer infoBytes,
		int infoLength,
		ByteBuffer cmdBytes,
		int cmdLength,
		ByteBuffer sectionBytes
	) {
		if (infoLength <= 0 || cmdLength <= 0) {
			return null;
		}
		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			return null;
		}

		int slot = (int) Math.floorMod(frameNumber, RING_SLOTS);
		int storage = com.butter.opt.visibility.gpu.GpuOcclusionCuller.getInstance().storageUsage();
		GpuBuffer infoBuf = ensureRingBuffer(
			device, infoRingBuffers, infoRingCapacities, slot,
			Math.max(RING_INITIAL_INFO_BYTES, infoLength),
			GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST | storage,
			"Butter ChunkSectionInfo Ring #" + slot
		);
		GpuBuffer cmdBuf = ensureRingBuffer(
			device, cmdRingBuffers, cmdRingCapacities, slot,
			Math.max(RING_INITIAL_CMD_BYTES, cmdLength),
			GpuBuffer.USAGE_INDIRECT_PARAMETERS | GpuBuffer.USAGE_COPY_DST | storage,
			"Butter IndirectCmd Ring #" + slot
		);
		if (infoBuf == null || cmdBuf == null) {
			return null;
		}

		GpuBufferSlice infoSlice = infoBuf.slice(0L, infoLength);
		GpuBufferSlice cmdSlice = cmdBuf.slice(0L, cmdLength);

		CommandEncoder activeEncoder = encoder != null ? encoder : device.createCommandEncoder();
		com.butter.metrics.TerrainGpuStats.getInstance().frameUploadBytes.addAndGet((long) infoLength + cmdLength);
		activeEncoder.writeToBuffer(infoSlice, infoBytes);
		// Never submitted here: every submit waits for the GPU to finish the one two before it, so an extra
		// one per frame halves how far the render thread can run ahead. The game submits once, at the end.
		activeEncoder.writeToBuffer(cmdSlice, cmdBytes);
		GpuBuffer sectionBuf = null;
		if (sectionBytes != null) {
			int sectionLength = sectionBytes.remaining();
			sectionBuf = ensureRingBuffer(
				device, sectionRingBuffers, sectionRingCapacities, slot,
				Math.max(RING_INITIAL_INFO_BYTES, sectionLength),
				GpuBuffer.USAGE_COPY_DST | storage,
				"Butter SectionBounds Ring #" + slot
			);
			com.butter.metrics.TerrainGpuStats.getInstance().frameUploadBytes.addAndGet(sectionLength);
			activeEncoder.writeToBuffer(sectionBuf.slice(0L, sectionLength), sectionBytes);
		}
		return new FrameUploadSlices(infoSlice, cmdBuf, sectionBuf);
	}

	public int runBudgetedDefragment(CommandEncoder encoder, long maxBudgetNanos) {
		if (encoder == null || maxBudgetNanos <= 0L) {
			return 0;
		}
		long deadline = System.nanoTime() + maxBudgetNanos;
		int totalMoves = 0;
		synchronized (trackedRegions) {
			int count = trackedRegions.size();
			if (count == 0) {
				return 0;
			}
			for (int checked = 0; checked < Math.min(4, count); checked++) {
				if (System.nanoTime() >= deadline) {
					break;
				}
				int idx = Math.floorMod(defragCursor++, count);
				RenderRegion region = trackedRegions.get(idx);
				if (region != null) {
					totalMoves += region.defragmentStep(encoder, 2);
				}
			}
		}
		return totalMoves;
	}

	/**
	 * Defragments a few regions on frames with no terrain upload, with an encoder of its own that is
	 * created only when one of the next regions in turn needs it. Render thread, outside any render pass.
	 *
	 * @return segments moved
	 */
	public int runIdleDefragment(long maxBudgetNanos) {
		boolean needed = false;
		synchronized (trackedRegions) {
			int count = trackedRegions.size();
			for (int i = 0; i < Math.min(4, count) && !needed; i++) {
				RenderRegion region = trackedRegions.get(Math.floorMod(defragCursor + i, count));
				needed = region != null && region.needsDefragment();
			}
			if (!needed) {
				defragCursor += Math.min(4, Math.max(1, count));
				return 0;
			}
		}
		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			return 0;
		}
		CommandEncoder encoder = device.createCommandEncoder();
		return runBudgetedDefragment(encoder, maxBudgetNanos);
	}

	public void reset() {
		synchronized (trackedRegions) {
			for (int i = 0; i < trackedRegions.size(); i++) {
				trackedRegions.get(i).releaseGpuArenas(true);
			}
			trackedRegions.clear();
		}
		for (int i = 0; i < RING_SLOTS; i++) {
			if (infoRingBuffers[i] != null && !infoRingBuffers[i].isClosed()) {
				try {
					infoRingBuffers[i].close();
				} catch (Throwable ignored) {
				}
			}
			infoRingBuffers[i] = null;
			infoRingCapacities[i] = 0;
			if (cmdRingBuffers[i] != null && !cmdRingBuffers[i].isClosed()) {
				try {
					cmdRingBuffers[i].close();
				} catch (Throwable ignored) {
				}
			}
			cmdRingBuffers[i] = null;
			cmdRingCapacities[i] = 0;
			if (sectionRingBuffers[i] != null && !sectionRingBuffers[i].isClosed()) {
				try {
					sectionRingBuffers[i].close();
				} catch (Throwable ignored) {
				}
			}
			sectionRingBuffers[i] = null;
			sectionRingCapacities[i] = 0;
		}
		synchronized (deferredLock) {
			for (int i = 0; i < deferredCloses.size(); i++) {
				GpuBuffer buf = deferredCloses.get(i).buffer;
				if (buf != null && !buf.isClosed()) {
					try {
						buf.close();
					} catch (Throwable ignored) {
					}
				}
			}
			deferredCloses.clear();
		}
		fallbackTripped.set(false);
	}

	public int getActiveSegmentCount() {
		int total = 0;
		synchronized (trackedRegions) {
			for (int i = 0; i < trackedRegions.size(); i++) {
				total += trackedRegions.get(i).getActiveSegmentCount();
			}
		}
		return total;
	}

	public long getTotalReusedAllocations() {
		long total = 0L;
		synchronized (trackedRegions) {
			for (int i = 0; i < trackedRegions.size(); i++) {
				total += trackedRegions.get(i).getTotalReusedAllocations();
			}
		}
		return total;
	}

	private long lastLoggedBytes;

	public long getAllocatedBytes() {
		long totalBytes = 0L;
		synchronized (trackedRegions) {
			for (int i = 0; i < trackedRegions.size(); i++) {
				totalBytes += trackedRegions.get(i).getAllocatedGpuBytes();
			}
		}
		return totalBytes;
	}

	/** Logs how much VRAM Butter's terrain holds, to tell a full graphics card from a Butter bug. */
	public void logMemory(String reason) {
		long allocated = 0L;
		long used = 0L;
		int regions;
		synchronized (trackedRegions) {
			regions = trackedRegions.size();
			for (int i = 0; i < regions; i++) {
				RenderRegion region = trackedRegions.get(i);
				allocated += region.getAllocatedGpuBytes();
				used += region.getUsedGpuBytes();
			}
		}
		int deferred;
		synchronized (deferredLock) {
			deferred = deferredCloses.size();
		}
		long rings = 0L;
		for (int i = 0; i < RING_SLOTS; i++) {
			rings += (long) infoRingCapacities[i] + cmdRingCapacities[i] + sectionRingCapacities[i];
		}
		ButterClientMod.LOGGER.info("[Butter] Terrain VRAM ({}): {} MB allocated, {} MB in use, {} regions, {} MB draw rings, {} buffers waiting to close.",
			reason, allocated >> 20, used >> 20, regions, rings >> 20, deferred);
	}

	public int getAllocatedKilobytes() {
		long totalBytes = 0L;
		synchronized (trackedRegions) {
			for (int i = 0; i < trackedRegions.size(); i++) {
				totalBytes += trackedRegions.get(i).getAllocatedGpuBytes();
			}
		}
		return (int) (totalBytes / 1024L);
	}

	private GpuBuffer ensureRingBuffer(
		GpuDevice device,
		GpuBuffer[] buffers,
		int[] capacities,
		int slot,
		int neededBytes,
		int usage,
		String label
	) {
		GpuBuffer current = buffers[slot];
		if (current != null && !current.isClosed() && capacities[slot] >= neededBytes) {
			return current;
		}
		int nextCap = Integer.highestOneBit(Math.max(neededBytes, capacities[slot] * 2));
		if (nextCap < neededBytes) {
			nextCap <<= 1;
		}
		final int allocCap = nextCap;
		GpuBuffer next = device.createBuffer(() -> label + " (" + allocCap + "B)", usage, allocCap);
		if (current != null && !current.isClosed()) {
			deferBufferClose(current);
		}
		buffers[slot] = next;
		capacities[slot] = allocCap;
		return next;
	}

	public void tripFallback(String stage, Throwable error) {
		logMemory("fallback");
		if (fallbackTripped.compareAndSet(false, true)) {
			ButterDiagnostics.getInstance().recordFallback();
			ButterClientMod.LOGGER.warn(
				"[Butter] RegionBufferPool tripped safe fallback at {}: {}",
				stage,
				error != null ? error.getMessage() : "unknown error",
				error
			);
		}
	}

	/** @param sectionBuffer per-section data for the GPU culler, or null when it is not culling */
	public record FrameUploadSlices(GpuBufferSlice chunkSectionInfosSlice, GpuBuffer commandBuffer, GpuBuffer sectionBuffer) {
	}

	private record DeferredCloseEntry(GpuBuffer buffer, long closeAfterFrame) {
	}
}
