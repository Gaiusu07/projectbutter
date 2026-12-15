package com.butter.opt.chunk;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.VertexLayoutDescriptor;
import com.butter.api.vulkan.VertexLayoutMode;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.core.SectionPos;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread-local buffer pool for subchunk mesh compilation.
 * <p>
 * Eliminates temporary allocation churn and lock contention on worker threads while
 * dynamically sizing scratch vertex buffers for both {@link VertexLayoutMode#COMPACT}
 * and {@link VertexLayoutMode#EXTENDED_SHADER} formats exposed by {@link ButterVulkanApi}.
 */
public final class ChunkMeshBufferPool {
	private static final int DEFAULT_SCRATCH_VERTEX_CAPACITY = 4096;
	private static final ChunkMeshBufferPool INSTANCE = new ChunkMeshBufferPool();

	private final CopyOnWriteArrayList<ThreadPoolSlot> registeredSlots = new CopyOnWriteArrayList<>();
	private final ConcurrentHashMap<SectionBufferBuilderPack, ThreadPoolSlot> packOwners =
		new ConcurrentHashMap<>();
	private final ThreadLocal<ThreadPoolSlot> threadSlot = ThreadLocal.withInitial(() -> {
		ThreadPoolSlot slot = new ThreadPoolSlot();
		registeredSlots.add(slot);
		return slot;
	});

	private final AtomicInteger layoutEpoch = new AtomicInteger(0);
	private final AtomicBoolean fallbackTripped = new AtomicBoolean(false);

	private ChunkMeshBufferPool() {
	}

	public static ChunkMeshBufferPool getInstance() {
		return INSTANCE;
	}

	public boolean isEnabled() {
		if (fallbackTripped.get()) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		return config.general.modEnabled
			&& config.vulkanChunk.vulkanPipelineEnabled
			&& config.vulkanChunk.optimizeChunkMeshUploads;
	}

	/**
	 * Acquires a cleared thread-local {@link SectionBufferBuilderPack}, or returns {@code null}
	 * if disabled, already in use on this thread, or fallback has tripped.
	 */
	public SectionBufferBuilderPack acquireThreadLocal() {
		if (!isEnabled()) {
			return null;
		}
		try {
			ThreadPoolSlot slot = threadSlot.get();
			registeredSlots.addIfAbsent(slot);
			int epoch = layoutEpoch.get();
			synchronized (slot) {
				if (slot.inUse) {
					return null;
				}
				if (slot.pack == null || slot.closed) {
					slot.pack = new SectionBufferBuilderPack();
					slot.closed = false;
					slot.pendingClose = false;
					packOwners.put(slot.pack, slot);
				} else {
					slot.pack.clearAll();
				}
				slot.ensureScratchForActiveLayout(DEFAULT_SCRATCH_VERTEX_CAPACITY, epoch);
				slot.inUse = true;
				return slot.pack;
			}
		} catch (Throwable t) {
			tripFallback("acquireThreadLocal", t);
			return null;
		}
	}

	/**
	 * Releases {@code pack} back to the current thread's pool slot if owned by it.
	 *
	 * @return {@code true} if handled by the thread-local pool; {@code false} to delegate to vanilla.
	 */
	public boolean releaseThreadLocal(SectionBufferBuilderPack pack) {
		if (pack == null) {
			return false;
		}
		try {
			ThreadPoolSlot owner = packOwners.get(pack);
			if (owner == null) {
				return false;
			}
			synchronized (owner) {
				if (owner.pack == pack && owner.inUse) {
					pack.clearAll();
					owner.inUse = false;
					if (owner.pendingClose) {
						packOwners.remove(pack, owner);
						owner.closeNow();
					}
					return true;
				}
			}
		} catch (Throwable t) {
			tripFallback("releaseThreadLocal", t);
		}
		return false;
	}

	/**
	 * Returns a cleared direct {@link ByteBuffer} sized dynamically for the active vertex layout
	 * ({@code COMPACT} or {@code EXTENDED_SHADER}) and requested {@code vertexCount}.
	 */
	public ByteBuffer acquireScratchBuffer(int vertexCount) {
		ThreadPoolSlot slot = threadSlot.get();
		int count = Math.max(256, vertexCount);
		int epoch = layoutEpoch.get();
		synchronized (slot) {
			ByteBuffer buffer = slot.ensureScratchForActiveLayout(count, epoch);
			buffer.clear();
			return buffer;
		}
	}

	/**
	 * Synchronizes the thread-local scratch buffer layout before subchunk compilation begins.
	 */
	public void onCompileBegin(SectionPos sectionPos) {
		if (!isEnabled() || sectionPos == null) {
			return;
		}
		try {
			ThreadPoolSlot slot = threadSlot.get();
			int epoch = layoutEpoch.get();
			synchronized (slot) {
				slot.ensureScratchForActiveLayout(DEFAULT_SCRATCH_VERTEX_CAPACITY, epoch);
			}
		} catch (Throwable t) {
			tripFallback("onCompileBegin", t);
		}
	}

	/**
	 * Performs lightweight post-compile cleanup on the current thread slot.
	 */
	public void onCompileEnd(SectionPos sectionPos) {
		if (!isEnabled() || sectionPos == null) {
			return;
		}
		try {
			ThreadPoolSlot slot = threadSlot.get();
			synchronized (slot) {
				if (slot.scratchBuffer != null) {
					slot.scratchBuffer.clear();
				}
			}
		} catch (Throwable t) {
			tripFallback("onCompileEnd", t);
		}
	}

	public VertexLayoutMode getCurrentThreadLayoutMode() {
		ThreadPoolSlot slot = threadSlot.get();
		synchronized (slot) {
			return slot.scratchMode;
		}
	}

	/**
	 * Invalidates cached scratch buffers across worker threads (e.g., when switching shader backends).
	 */
	public void invalidateScratchBuffers() {
		layoutEpoch.incrementAndGet();
	}

	/**
	 * Closes all idle thread-local packs and schedules active ones for close upon release.
	 */
	public void closeAll() {
		for (ThreadPoolSlot slot : registeredSlots) {
			try {
				synchronized (slot) {
					if (slot.inUse) {
						slot.pendingClose = true;
					} else {
						if (slot.pack != null) {
							packOwners.remove(slot.pack, slot);
						}
						slot.closeNow();
					}
				}
			} catch (Throwable t) {
				ButterClientMod.LOGGER.warn("[Butter] Error closing thread-local chunk buffer slot.", t);
			}
		}
		registeredSlots.clear();
		fallbackTripped.set(false);
	}

	public void tripFallback(String stage, Throwable error) {
		if (fallbackTripped.compareAndSet(false, true)) {
			ButterClientMod.LOGGER.warn(
				"[Butter] ChunkMeshBufferPool tripped safe vanilla fallback at {}: {}",
				stage,
				error != null ? error.getMessage() : "unknown error",
				error
			);
		}
	}

	private static final class ThreadPoolSlot {
		private SectionBufferBuilderPack pack;
		private boolean inUse = false;
		private boolean closed = false;
		private boolean pendingClose = false;
		private ByteBuffer scratchBuffer;
		private VertexLayoutMode scratchMode = VertexLayoutMode.COMPACT;
		private int scratchEpoch = -1;

		private ByteBuffer ensureScratchForActiveLayout(int minVertexCapacity, int epoch) {
			VertexLayoutDescriptor descriptor = ButterVulkanApi.getInstance()
				.getVertexFormatProvider()
				.getChunkVertexLayout();
			int requiredBytes = Math.multiplyExact(minVertexCapacity, descriptor.strideBytes());

			if (scratchBuffer == null
				|| scratchMode != descriptor.mode()
				|| scratchEpoch != epoch
				|| scratchBuffer.capacity() < requiredBytes) {
				scratchBuffer = ByteBuffer.allocateDirect(requiredBytes).order(ByteOrder.nativeOrder());
				scratchMode = descriptor.mode();
				scratchEpoch = epoch;
			}
			return scratchBuffer;
		}

		private void closeNow() {
			closed = true;
			pendingClose = false;
			inUse = false;
			scratchBuffer = null;
			if (pack != null) {
				pack.close();
				pack = null;
			}
		}
	}
}
