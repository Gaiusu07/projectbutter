package com.butter.opt.chunk.buffer;

import com.butter.core.ButterClientMod;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.IndexType;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Global shared quad index buffer ({@code 0, 1, 2, 2, 3, 0, ...}) uploaded once to Vulkan
 * memory so all non-sorted terrain layers ({@code SOLID}, {@code CUTOUT}, and unsorted
 * {@code TRANSLUCENT}) reuse a single GPU index buffer without duplicating index allocations
 * per subchunk.
 */
public final class SharedQuadIndexBuffer {
	private static final int INITIAL_INDEX_CAPACITY = 16384 * 6; // 16,384 quads
	private static final SharedQuadIndexBuffer INSTANCE = new SharedQuadIndexBuffer();

	private GpuBuffer gpuBuffer;
	private int capacityIndices = 0;

	private SharedQuadIndexBuffer() {
	}

	public static SharedQuadIndexBuffer getInstance() {
		return INSTANCE;
	}

	public synchronized GpuBuffer ensureCapacity(int requiredIndexCount, CommandEncoder encoder) {
		if (requiredIndexCount <= 0) {
			return gpuBuffer;
		}
		int quadIndices = ((requiredIndexCount + 5) / 6) * 6;
		if (gpuBuffer != null && !gpuBuffer.isClosed() && capacityIndices >= quadIndices) {
			return gpuBuffer;
		}

		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			return null;
		}

		int nextIndices = Math.max(INITIAL_INDEX_CAPACITY, Math.max(capacityIndices * 2, quadIndices));
		long byteSize = (long) nextIndices * Integer.BYTES;

		GpuBuffer nextBuffer = device.createBuffer(
			() -> "Butter SharedQuadIndexBuffer (" + nextIndices + " idx)",
			GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST,
			byteSize
		);

		ByteBuffer staging = ByteBuffer.allocateDirect((int) byteSize).order(ByteOrder.LITTLE_ENDIAN);
		int quadCount = nextIndices / 6;
		for (int q = 0; q < quadCount; q++) {
			int baseVert = q * 4;
			staging.putInt(baseVert);
			staging.putInt(baseVert + 1);
			staging.putInt(baseVert + 2);
			staging.putInt(baseVert + 2);
			staging.putInt(baseVert + 3);
			staging.putInt(baseVert);
		}
		staging.flip();

		CommandEncoder activeEncoder = encoder != null ? encoder : device.createCommandEncoder();
		activeEncoder.writeToBuffer(nextBuffer.slice(0L, byteSize), staging);
		if (encoder == null) {
			activeEncoder.submit();
		}

		if (gpuBuffer != null && !gpuBuffer.isClosed()) {
			RegionBufferPool.getInstance().deferBufferClose(gpuBuffer);
		}
		gpuBuffer = nextBuffer;
		capacityIndices = nextIndices;
		return gpuBuffer;
	}

	public synchronized GpuBuffer getBuffer() {
		if (gpuBuffer == null || gpuBuffer.isClosed()) {
			return null;
		}
		return gpuBuffer;
	}

	public IndexType getIndexType() {
		return IndexType.INT;
	}

	public synchronized int getCapacityIndices() {
		return capacityIndices;
	}

	public synchronized void close() {
		if (gpuBuffer != null && !gpuBuffer.isClosed()) {
			try {
				gpuBuffer.close();
			} catch (Throwable t) {
				ButterClientMod.LOGGER.warn("[Butter] Failed to close SharedQuadIndexBuffer.", t);
			}
		}
		gpuBuffer = null;
		capacityIndices = 0;
	}
}
