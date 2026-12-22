package com.butter.opt.chunk.buffer;

import com.butter.core.ButterClientMod;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * GPU-backed segmented arena backed by a real Vulkan {@link GpuBuffer} with O(log N)
 * sorted free-list coalescing, stride-exact alignment (so {@code baseVertex = offset / stride}),
 * GPU-to-GPU copy growth, and frame-budgeted tail defragmentation.
 */
public final class VulkanBufferArena {
	@FunctionalInterface
	public interface SegmentRelocationCallback {
		void onSegmentRelocated(Segment relocatedSegment, int oldOffsetBytes, int newOffsetBytes);
	}

	private final String debugName;
	private final int bufferUsage;
	private final int alignmentBytes;
	private final int initialCapacity;
	private final int maxCapacity;
	private final Object lock = new Object();
	private final List<Segment> freeList = new ArrayList<>(32);
	private final List<Segment> allocatedList = new ArrayList<>(64);
	private final AtomicInteger activeSegments = new AtomicInteger(0);
	private final AtomicLong totalReusedCount = new AtomicLong(0L);

	private GpuBuffer gpuBuffer;
	private GpuBufferSlice fullSlice;
	private int capacityBytes = 0;
	/** Bytes in segments now, the most ever at once, and the peak last reported to the size learner. */
	private int usedBytes;
	private int peakUsedBytes;
	/** Allocations and frees so far; the pool's last look at it, and how many looks in a row found no change. */
	private int changes;
	int seenChanges = -1;
	int quietLooks;
	boolean sampled;
	/** Past this capacity the buffer grows by a quarter instead of a half. */
	private volatile int slowGrowFromBytes = Integer.MAX_VALUE;
	/**
	 * The region stopped changing: its empty room past an eighth of what it holds is given back once. Cleared when it
	 * grows again, so a region being built in does not shrink and grow over and over.
	 */
	private boolean settled;

	public VulkanBufferArena(int initialCapacity, int maxCapacity) {
		this("Butter Arena", GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_COPY_SRC, 16, initialCapacity, maxCapacity);
	}

	public VulkanBufferArena(
		String debugName,
		int bufferUsage,
		int alignmentBytes,
		int initialCapacity,
		int maxCapacity
	) {
		this.debugName = debugName;
		this.bufferUsage = bufferUsage | GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_COPY_SRC;
		this.alignmentBytes = Math.max(4, alignmentBytes);
		this.initialCapacity = alignUp(Math.max(4096, initialCapacity));
		this.maxCapacity = Math.max(this.initialCapacity, alignUp(maxCapacity));
	}

	/**
	 * Allocates an aligned GPU segment and uploads {@code payload} via {@code encoder}.
	 */
	public Segment allocateAndUpload(CommandEncoder encoder, ByteBuffer payload) {
		if (payload == null || payload.remaining() <= 0) {
			return null;
		}
		int byteCount = payload.remaining();
		Segment seg = allocate(byteCount, encoder);
		if (seg == null) {
			return null;
		}
		upload(encoder, seg, payload);
		return seg;
	}

	public Segment allocate(int requestedBytes, CommandEncoder encoder) {
		if (requestedBytes <= 0) {
			return null;
		}
		int needed = alignUp(requestedBytes);
		synchronized (lock) {
			if (gpuBuffer == null || gpuBuffer.isClosed()) {
				if (!createGpuBufferLocked(Math.max(initialCapacity, needed))) {
					return null;
				}
			}

			int bestIndex = findBestFitLocked(needed);
			if (bestIndex < 0) {
				if (!growLocked(needed, encoder)) {
					return null;
				}
				bestIndex = findBestFitLocked(needed);
				if (bestIndex < 0) {
					return null;
				}
			}

			Segment free = freeList.get(bestIndex);
			if (free.reused) {
				totalReusedCount.incrementAndGet();
			}
			int allocOffset = free.offset;
			int remaining = free.capacity - needed;
			Segment result;
			if (remaining >= alignmentBytes) {
				free.offset = allocOffset + needed;
				free.capacity = remaining;
				result = new Segment(allocOffset, needed, true);
			} else {
				freeList.remove(bestIndex);
				result = new Segment(allocOffset, free.capacity, true);
			}
			allocatedList.add(result);
			activeSegments.incrementAndGet();
			usedBytes += result.capacity;
			changes++;
			peakUsedBytes = Math.max(peakUsedBytes, usedBytes);
			return result;
		}
	}

	public void upload(CommandEncoder encoder, Segment segment, ByteBuffer payload) {
		if (segment == null || payload == null || payload.remaining() <= 0) {
			return;
		}
		GpuBuffer buffer;
		synchronized (lock) {
			buffer = this.gpuBuffer;
			if (buffer == null || buffer.isClosed() || segment.offset + payload.remaining() > capacityBytes) {
				return;
			}
		}
		com.butter.metrics.TerrainGpuStats.getInstance().meshUploadBytes.addAndGet(payload.remaining());
		GpuBufferSlice slice = buffer.slice(segment.offset, payload.remaining());
		if (encoder != null) {
			encoder.writeToBuffer(slice, payload);
		} else {
			GpuDevice device = RenderSystem.tryGetDevice();
			if (device != null) {
				device.createCommandEncoder().writeToBuffer(slice, payload);
			}
		}
	}

	public void free(Segment segment) {
		if (segment == null) {
			return;
		}
		synchronized (lock) {
			// Freed before, or the buffer was given up since: the place may belong to another section by now.
			if (gpuBuffer == null || !allocatedList.remove(segment)) {
				return;
			}
			usedBytes = Math.max(0, usedBytes - segment.capacity);
			changes++;
			activeSegments.updateAndGet(v -> Math.max(0, v - 1));
			insertAndCoalesceLocked(segment, true);
		}
	}

	/**
	 * Performs up to {@code maxMoves} GPU-to-GPU segment relocations from tail offsets into
	 * lower free gaps when fragmentation is significant and frame budget remains.
	 */
	public int defragmentStep(
		CommandEncoder encoder,
		int maxMoves,
		SegmentRelocationCallback callback
	) {
		if (encoder == null || maxMoves <= 0) {
			return 0;
		}
		int moves = 0;
		synchronized (lock) {
			if (gpuBuffer == null || gpuBuffer.isClosed() || freeList.size() <= 1 || allocatedList.isEmpty()) {
				return 0;
			}
			while (moves < maxMoves && !freeList.isEmpty()) {
				Segment firstGap = freeList.get(0);
				int tailIdx = findHighestOffsetSegmentFittingLocked(firstGap.capacity, firstGap.offset);
				if (tailIdx < 0) {
					break;
				}
				Segment tailSeg = allocatedList.get(tailIdx);
				int oldOffset = tailSeg.offset;
				int segSize = tailSeg.capacity;

				int newOffset = firstGap.offset;
				int gapRemaining = firstGap.capacity - segSize;
				if (gapRemaining >= alignmentBytes) {
					firstGap.offset += segSize;
					firstGap.capacity = gapRemaining;
				} else {
					freeList.remove(0);
				}

				GpuBufferSlice src = gpuBuffer.slice(oldOffset, segSize);
				GpuBufferSlice dst = gpuBuffer.slice(newOffset, segSize);
				encoder.copyToBuffer(src, dst);
				com.butter.metrics.TerrainGpuStats.getInstance().defragMoves.incrementAndGet();
				com.butter.metrics.TerrainGpuStats.getInstance().defragBytes.addAndGet(segSize);

				tailSeg.offset = newOffset;
				tailSeg.reused = true;
				totalReusedCount.incrementAndGet();

				insertAndCoalesceLocked(new Segment(oldOffset, segSize, true), true);
				if (callback != null) {
					callback.onSegmentRelocated(tailSeg, oldOffset, newOffset);
				}
				moves++;
			}
		}
		return moves;
	}

	/**
	 * Moves the buffer into a smaller one when most of it sits empty past the last segment in use
	 * (defragmentation moves segments toward the start, so the tail empties over time). Segment
	 * offsets do not change, so no draw command needs rebuilding. Render thread, before the frame's
	 * draw commands are built.
	 *
	 * @return whether the buffer shrank
	 */
	/** Whether {@link #trimToFit} would shrink the buffer. */
	public boolean wantsTrim() {
		synchronized (lock) {
			return trimTargetLocked() > 0;
		}
	}

	/** New capacity a trim would leave, or 0 when it would not shrink the buffer. */
	private int trimTargetLocked() {
		if (gpuBuffer == null || gpuBuffer.isClosed()) {
			return 0;
		}
		int usedEnd = 0;
		for (int i = 0, n = allocatedList.size(); i < n; i++) {
			Segment s = allocatedList.get(i);
			usedEnd = Math.max(usedEnd, s.offset + s.capacity);
		}
		if (capacityBytes > initialCapacity * 2 && usedEnd <= capacityBytes / 2) {
			int newCap = Math.max(initialCapacity, alignUp(usedEnd + (usedEnd >> 2)));
			return newCap < capacityBytes ? newCap : 0;
		}
		if (settled && usedEnd > 0) {
			int newCap = alignUp(usedEnd + (usedEnd >> 3));
			// Only when it gives back a sixth or more: a copy for a few kilobytes is not worth it.
			return newCap <= capacityBytes - capacityBytes / 6 ? newCap : 0;
		}
		return 0;
	}

	void markSettled() {
		synchronized (lock) {
			settled = true;
		}
	}

	public boolean trimToFit(CommandEncoder encoder) {
		if (encoder == null) {
			return false;
		}
		synchronized (lock) {
			int newCap = trimTargetLocked();
			if (newCap <= 0) {
				return false;
			}
			settled = false;
			int usedEnd = 0;
			for (int i = 0, n = allocatedList.size(); i < n; i++) {
				Segment s = allocatedList.get(i);
				usedEnd = Math.max(usedEnd, s.offset + s.capacity);
			}
			GpuDevice device = RenderSystem.tryGetDevice();
			if (device == null) {
				return false;
			}
			final int cap = newCap;
			GpuBuffer newBuf = device.createBuffer(() -> debugName + " (" + cap + "B)", bufferUsage, cap);
			if (usedEnd > 0) {
				encoder.copyToBuffer(gpuBuffer.slice(0L, usedEnd), newBuf.slice(0L, usedEnd));
			}
			RegionBufferPool.getInstance().deferBufferClose(gpuBuffer);
			this.gpuBuffer = newBuf;
			this.fullSlice = newBuf.slice();
			this.capacityBytes = cap;
			// Free space past the new end goes away; free space below it stays.
			for (int i = freeList.size() - 1; i >= 0; i--) {
				Segment free = freeList.get(i);
				if (free.offset >= cap) {
					freeList.remove(i);
				} else if (free.offset + free.capacity > cap) {
					free.capacity = cap - free.offset;
				}
			}
			if (usedEnd < cap) {
				Segment tail = freeList.isEmpty() ? null : freeList.get(freeList.size() - 1);
				if (tail == null || tail.offset + tail.capacity < cap) {
					int start = tail == null ? usedEnd : Math.max(usedEnd, tail.offset + tail.capacity);
					if (cap - start >= alignmentBytes) {
						freeList.add(new Segment(start, cap - start, false));
					}
				}
			}
			return true;
		}
	}

	/** Bytes held by segments in use. */
	public int getUsedBytes() {
		synchronized (lock) {
			int used = 0;
			for (int i = 0, n = allocatedList.size(); i < n; i++) {
				used += allocatedList.get(i).capacity;
			}
			return used;
		}
	}

	public int getFreeGapCount() {
		synchronized (lock) {
			return freeList.size();
		}
	}

	public GpuBuffer getGpuBuffer() {
		synchronized (lock) {
			return (gpuBuffer != null && !gpuBuffer.isClosed()) ? gpuBuffer : null;
		}
	}

	public GpuBufferSlice getGpuBufferSlice() {
		synchronized (lock) {
			return (gpuBuffer != null && !gpuBuffer.isClosed()) ? fullSlice : null;
		}
	}

	public void reset(boolean immediateClose) {
		GpuBuffer old;
		synchronized (lock) {
			old = this.gpuBuffer;
			this.gpuBuffer = null;
			this.fullSlice = null;
			this.freeList.clear();
			this.allocatedList.clear();
			this.activeSegments.set(0);
			this.capacityBytes = 0;
			this.usedBytes = 0;
		}
		if (old != null && !old.isClosed()) {
			if (immediateClose) {
				try {
					old.close();
				} catch (Throwable t) {
					ButterClientMod.LOGGER.warn("[Butter] Error closing arena GPU buffer {}.", debugName, t);
				}
			} else {
				RegionBufferPool.getInstance().deferBufferClose(old);
			}
		}
	}

	public int getAlignmentBytes() {
		return alignmentBytes;
	}

	public int getActiveSegmentCount() {
		return activeSegments.get();
	}

	public int getTotalCapacityBytes() {
		synchronized (lock) {
			return capacityBytes;
		}
	}

	/** The most bytes the segments ever held at once. */
	public int getPeakUsedBytes() {
		synchronized (lock) {
			return peakUsedBytes;
		}
	}

	int getChangeCount() {
		synchronized (lock) {
			return changes;
		}
	}

	void setSlowGrowFromBytes(int bytes) {
		this.slowGrowFromBytes = bytes;
	}

	public long getTotalReusedCount() {
		return totalReusedCount.get();
	}

	private boolean createGpuBufferLocked(int size) {
		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			return false;
		}
		int clamped = Math.min(maxCapacity, alignUp(size));
		GpuBuffer buf = device.createBuffer(() -> debugName + " (" + clamped + "B)", bufferUsage, clamped);
		this.gpuBuffer = buf;
		this.fullSlice = buf.slice();
		this.capacityBytes = clamped;
		this.freeList.clear();
		this.allocatedList.clear();
		this.freeList.add(new Segment(0, clamped, false));
		return true;
	}

	private boolean growLocked(int needed, CommandEncoder encoder) {
		if (capacityBytes >= maxCapacity) {
			return false;
		}
		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			return false;
		}
		// Grow by half, not double: every region arena keeps less empty room in VRAM. Past the typical size, by a quarter.
		int step = capacityBytes >= slowGrowFromBytes ? capacityBytes >> 2 : capacityBytes >> 1;
		settled = false;
		int newCap = Math.min(maxCapacity, alignUp(Math.max(capacityBytes + step, capacityBytes + needed)));
		if (newCap <= capacityBytes) {
			return false;
		}

		GpuBuffer oldBuf = this.gpuBuffer;
		int oldCap = this.capacityBytes;
		GpuBuffer newBuf = device.createBuffer(() -> debugName + " (" + newCap + "B)", bufferUsage, newCap);

		if (oldBuf != null && !oldBuf.isClosed() && oldCap > 0) {
			CommandEncoder activeEncoder = encoder != null ? encoder : device.createCommandEncoder();
			activeEncoder.copyToBuffer(oldBuf.slice(0L, oldCap), newBuf.slice(0L, oldCap));
			RegionBufferPool.getInstance().deferBufferClose(oldBuf);
		}

		this.gpuBuffer = newBuf;
		this.fullSlice = newBuf.slice();
		this.capacityBytes = newCap;

		int addedCap = newCap - oldCap;
		if (!freeList.isEmpty()) {
			Segment tail = freeList.get(freeList.size() - 1);
			if (tail.offset + tail.capacity == oldCap) {
				tail.capacity += addedCap;
				return true;
			}
		}
		freeList.add(new Segment(oldCap, addedCap, false));
		return true;
	}

	private int findBestFitLocked(int needed) {
		int bestIdx = -1;
		int bestDiff = Integer.MAX_VALUE;
		for (int i = 0, size = freeList.size(); i < size; i++) {
			Segment candidate = freeList.get(i);
			if (candidate.capacity >= needed) {
				int diff = candidate.capacity - needed;
				if (diff < bestDiff) {
					bestDiff = diff;
					bestIdx = i;
					if (diff == 0) {
						break;
					}
				}
			}
		}
		return bestIdx;
	}

	private int findHighestOffsetSegmentFittingLocked(int maxCapacityBytes, int minOffsetExclusive) {
		int bestIdx = -1;
		int highestOffset = minOffsetExclusive;
		for (int i = 0, n = allocatedList.size(); i < n; i++) {
			Segment s = allocatedList.get(i);
			if (s.capacity <= maxCapacityBytes && s.offset > highestOffset) {
				highestOffset = s.offset;
				bestIdx = i;
			}
		}
		return bestIdx;
	}

	private void insertAndCoalesceLocked(Segment segment, boolean markReused) {
		int lo = 0;
		int hi = freeList.size();
		int targetOffset = segment.offset;
		while (lo < hi) {
			int mid = (lo + hi) >>> 1;
			if (freeList.get(mid).offset < targetOffset) {
				lo = mid + 1;
			} else {
				hi = mid;
			}
		}

		Segment mergedLeft = null;
		if (lo > 0) {
			Segment prev = freeList.get(lo - 1);
			if (prev.offset + prev.capacity == targetOffset) {
				prev.capacity += segment.capacity;
				prev.reused = prev.reused || markReused;
				mergedLeft = prev;
			}
		}

		if (lo < freeList.size()) {
			Segment next = freeList.get(lo);
			if (mergedLeft != null) {
				if (mergedLeft.offset + mergedLeft.capacity == next.offset) {
					mergedLeft.capacity += next.capacity;
					mergedLeft.reused = mergedLeft.reused || next.reused;
					freeList.remove(lo);
				}
				return;
			}
			if (targetOffset + segment.capacity == next.offset) {
				next.offset = targetOffset;
				next.capacity += segment.capacity;
				next.reused = next.reused || markReused;
				return;
			}
		}

		if (mergedLeft == null) {
			segment.reused = segment.reused || markReused;
			freeList.add(lo, segment);
		}
	}

	private int alignUp(int value) {
		int rem = value % alignmentBytes;
		return rem == 0 ? value : (value + (alignmentBytes - rem));
	}

	public static final class Segment {
		int offset;
		int capacity;
		boolean reused;

		private Segment(int offset, int capacity, boolean reused) {
			this.offset = offset;
			this.capacity = capacity;
			this.reused = reused;
		}

		public int offset() {
			return offset;
		}

		public int capacity() {
			return capacity;
		}
	}
}
