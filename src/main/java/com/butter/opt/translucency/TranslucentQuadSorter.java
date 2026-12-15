package com.butter.opt.translucency;

import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.renderpearl.api.pipeline.IndexType;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.LongAdder;

/**
 * Worker-thread primitive sorter for translucent quads using Insertion Sort for small quad
 * counts ({@code <= 32}) and 4-pass LSD Radix/Counting Sort for larger sections, writing
 * directly into reusable thread-local primitive arrays and a reusable direct {@link ByteBuffer}.
 */
public final class TranslucentQuadSorter {
	private static final int INSERTION_SORT_THRESHOLD = 32;
	private static final ThreadLocal<SortScratch> SCRATCH = ThreadLocal.withInitial(SortScratch::new);
	private static final float PLANE_EPS = 1.0f / 1024.0f;

	public static final LongAdder INSERTION_SORTS = new LongAdder();
	public static final LongAdder RADIX_SORTS = new LongAdder();
	public static final LongAdder AXIS_SORTS = new LongAdder();
	public static final LongAdder TOPO_SORTS = new LongAdder();
	public static final LongAdder TOPO_CYCLE_FALLBACKS = new LongAdder();
	public static final LongAdder SORTED_QUADS = new LongAdder();
	public static final LongAdder SORT_NANOS = new LongAdder();

	private TranslucentQuadSorter() {
	}

	/**
	 * Sorts a section's quads back-to-front for the section-local camera position, picking the
	 * method its classification calls for: a topological sort for mixed-axis aligned quads, the
	 * distance along the axis for single-axis ones, 3D centroid distance otherwise. Writes the
	 * index buffer into a reusable per-thread direct buffer (valid until this thread sorts again).
	 */
	public static ByteBuffer sortSection(TranslucentSectionData data, float localCamX, float localCamY, float localCamZ) {
		if (data == null) {
			return null;
		}
		int quadCount = data.quadCount();
		float[] centroids = data.centroids();
		if (centroids == null || quadCount <= 0 || centroids.length < quadCount * 3) {
			return null;
		}
		long start = System.nanoTime();
		IndexType resolvedType = data.indexType() != null ? data.indexType() : IndexType.SHORT;
		SortScratch scratch = SCRATCH.get();
		scratch.ensureCapacity(quadCount, resolvedType);

		boolean sorted = false;
		if (data.usesTopoSort()) {
			sorted = topoSort(data, quadCount, localCamX, localCamY, localCamZ, scratch);
			if (sorted) {
				TOPO_SORTS.increment();
			} else {
				TOPO_CYCLE_FALLBACKS.increment();
			}
		}
		if (!sorted) {
			byte axis = data.sortAxis();
			fillKeys(centroids, quadCount, axis, localCamX, localCamY, localCamZ, scratch.keys, scratch.indices);
			if (axis >= 0) {
				AXIS_SORTS.increment();
			}
			sortKeys(scratch, quadCount);
		}
		ByteBuffer out = writeIndices(scratch, quadCount, resolvedType);
		SORTED_QUADS.add(quadCount);
		SORT_NANOS.add(System.nanoTime() - start);
		return out;
	}

	/**
	 * Sorts quads back-to-front by 3D centroid distance (sections Butter did not classify).
	 */
	public static ByteBuffer sortToDirectBuffer(
		float[] centroids,
		int quadCount,
		IndexType indexType,
		float localCamX,
		float localCamY,
		float localCamZ
	) {
		if (centroids == null || quadCount <= 0 || centroids.length < quadCount * 3) {
			return null;
		}
		long start = System.nanoTime();
		IndexType resolvedType = indexType != null ? indexType : IndexType.SHORT;
		SortScratch scratch = SCRATCH.get();
		scratch.ensureCapacity(quadCount, resolvedType);
		fillKeys(centroids, quadCount, (byte) -1, localCamX, localCamY, localCamZ, scratch.keys, scratch.indices);
		sortKeys(scratch, quadCount);
		ByteBuffer out = writeIndices(scratch, quadCount, resolvedType);
		SORTED_QUADS.add(quadCount);
		SORT_NANOS.add(System.nanoTime() - start);
		return out;
	}

	/** Keys whose ascending order is descending distance (3D, or along {@code axis} when >= 0). */
	private static void fillKeys(float[] centroids, int quadCount, byte axis, float camX, float camY, float camZ, int[] keys, int[] indices) {
		for (int i = 0; i < quadCount; i++) {
			int base = i * 3;
			float dist;
			if (axis >= 0) {
				float cam = axis == 0 ? camX : axis == 1 ? camY : camZ;
				dist = Math.abs(centroids[base + axis] - cam);
			} else {
				float dx = centroids[base] - camX;
				float dy = centroids[base + 1] - camY;
				float dz = centroids[base + 2] - camZ;
				dist = dx * dx + dy * dy + dz * dz;
			}
			if (!(dist > 0.0f)) {
				dist = 0.0f;
			}
			// Non-negative float bits order like the floats; inverting makes far sort first.
			keys[i] = (~Float.floatToRawIntBits(dist)) & 0x7FFFFFFF;
			indices[i] = i;
		}
	}

	private static void sortKeys(SortScratch scratch, int quadCount) {
		if (quadCount <= INSERTION_SORT_THRESHOLD) {
			insertionSort(scratch.keys, scratch.indices, quadCount);
			INSERTION_SORTS.increment();
		} else {
			radixSort31Bit(scratch.keys, scratch.indices, scratch.tmpKeys, scratch.tmpIndices, scratch.counts, quadCount);
			RADIX_SORTS.increment();
		}
	}

	/**
	 * Back-to-front order of axis-aligned quads from which side of each other's planes they lie.
	 * Quad j must be drawn after quad i when part of j is on the camera's side of i's plane and
	 * part of i is beyond j's plane (as seen from the camera). Parallel quads on opposite sides of
	 * the camera get no edge: no view ray crosses both. The result depends only on which side of
	 * each plane the camera is, so it stays exact until a plane is crossed. Ties go to the farther
	 * quad first. Returns false on a cycle (interlocking geometry), and the caller falls back to
	 * distance sorting.
	 */
	private static boolean topoSort(TranslucentSectionData data, int n, float camX, float camY, float camZ, SortScratch scratch) {
		byte[] axisOf = data.quadAxis();
		float[] bounds = data.bounds();
		float[] centroids = data.centroids();
		if (axisOf == null || bounds == null || axisOf.length < n || bounds.length < n * 6) {
			return false;
		}
		int words = (n + 63) >>> 6;
		scratch.ensureTopo(n, words);
		long[] adj = scratch.adj;
		int[] indeg = scratch.indeg;
		int[] side = scratch.side;
		float[] dist = scratch.dist;
		java.util.Arrays.fill(adj, 0, n * words, 0L);
		java.util.Arrays.fill(indeg, 0, n, 0);

		for (int i = 0; i < n; i++) {
			int a = axisOf[i];
			float plane = bounds[i * 6 + a];
			float cam = a == 0 ? camX : a == 1 ? camY : camZ;
			float d = cam - plane;
			// +1 camera above the plane, -1 below, 0 on it (edge-on: orders nothing)
			side[i] = d > PLANE_EPS ? 1 : d < -PLANE_EPS ? -1 : 0;
			int c = i * 3;
			float dx = centroids[c] - camX;
			float dy = centroids[c + 1] - camY;
			float dz = centroids[c + 2] - camZ;
			dist[i] = dx * dx + dy * dy + dz * dz;
		}

		for (int i = 0; i < n; i++) {
			int si = side[i];
			if (si == 0) {
				continue;
			}
			int ai = axisOf[i];
			float pi = bounds[i * 6 + ai];
			for (int j = 0; j < n; j++) {
				if (j == i || side[j] == 0) {
					continue;
				}
				// part of j on the camera's side of i's plane
				boolean jNearOfI = si > 0 ? bounds[j * 6 + 3 + ai] > pi + PLANE_EPS : bounds[j * 6 + ai] < pi - PLANE_EPS;
				if (!jNearOfI) {
					continue;
				}
				int aj = axisOf[j];
				float pj = bounds[j * 6 + aj];
				// part of i beyond j's plane
				boolean iFarOfJ = side[j] > 0 ? bounds[i * 6 + aj] < pj - PLANE_EPS : bounds[i * 6 + 3 + aj] > pj + PLANE_EPS;
				if (!iFarOfJ) {
					continue;
				}
				int w = i * words + (j >>> 6);
				long bit = 1L << (j & 63);
				if ((adj[w] & bit) == 0) {
					adj[w] |= bit;
					indeg[j]++;
				}
			}
		}

		int[] order = scratch.indices;
		boolean[] done = scratch.done;
		java.util.Arrays.fill(done, 0, n, false);
		for (int out = 0; out < n; out++) {
			int pick = -1;
			float pickDist = -1.0f;
			for (int k = 0; k < n; k++) {
				if (!done[k] && indeg[k] == 0 && dist[k] > pickDist) {
					pick = k;
					pickDist = dist[k];
				}
			}
			if (pick < 0) {
				return false;
			}
			done[pick] = true;
			order[out] = pick;
			int row = pick * words;
			for (int w = 0; w < words; w++) {
				long bits = adj[row + w];
				while (bits != 0L) {
					int j = (w << 6) + Long.numberOfTrailingZeros(bits);
					bits &= bits - 1;
					indeg[j]--;
				}
			}
		}
		return true;
	}

	private static ByteBuffer writeIndices(SortScratch scratch, int quadCount, IndexType resolvedType) {
		int[] indices = scratch.indices;
		ByteBuffer out = scratch.indexBuffer;
		out.clear();
		if (resolvedType == IndexType.SHORT) {
			for (int i = 0; i < quadCount; i++) {
				int vBase = indices[i] << 2;
				out.putShort((short) vBase);
				out.putShort((short) (vBase + 1));
				out.putShort((short) (vBase + 2));
				out.putShort((short) (vBase + 2));
				out.putShort((short) (vBase + 3));
				out.putShort((short) vBase);
			}
		} else {
			for (int i = 0; i < quadCount; i++) {
				int vBase = indices[i] << 2;
				out.putInt(vBase);
				out.putInt(vBase + 1);
				out.putInt(vBase + 2);
				out.putInt(vBase + 2);
				out.putInt(vBase + 3);
				out.putInt(vBase);
			}
		}
		out.flip();
		return out;
	}

	/**
	 * Fallback centroid extractor for sections whose {@code CompactVectorArray} was produced outside
	 * {@link com.butter.opt.chunk.mesh.ButterTerrainMesher}.
	 */
	public static float[] extractCentroids(CompactVectorArray array) {
		if (array == null || array.size() <= 0) {
			return null;
		}
		int n = array.size();
		float[] out = new float[n * 3];
		for (int i = 0; i < n; i++) {
			int base = i * 3;
			out[base] = array.getX(i);
			out[base + 1] = array.getY(i);
			out[base + 2] = array.getZ(i);
		}
		return out;
	}

	private static void insertionSort(int[] keys, int[] indices, int n) {
		for (int i = 1; i < n; i++) {
			int key = keys[i];
			int idx = indices[i];
			int j = i - 1;
			while (j >= 0 && keys[j] > key) {
				keys[j + 1] = keys[j];
				indices[j + 1] = indices[j];
				j--;
			}
			keys[j + 1] = key;
			indices[j + 1] = idx;
		}
	}

	private static void radixSort31Bit(
		int[] keys,
		int[] indices,
		int[] tmpKeys,
		int[] tmpIndices,
		int[] counts,
		int n
	) {
		int[] srcKeys = keys;
		int[] srcIdx = indices;
		int[] dstKeys = tmpKeys;
		int[] dstIdx = tmpIndices;

		boolean swapped = false;
		for (int pass = 0; pass < 4; pass++) {
			int shift = pass * 8;
			java.util.Arrays.fill(counts, 0);

			int firstByte = (srcKeys[0] >>> shift) & 0xFF;
			boolean allSame = true;
			for (int i = 0; i < n; i++) {
				int b = (srcKeys[i] >>> shift) & 0xFF;
				counts[b]++;
				if (b != firstByte) {
					allSame = false;
				}
			}
			if (allSame) {
				continue;
			}

			int running = 0;
			int bucketLimit = (pass == 3) ? 128 : 256;
			for (int b = 0; b < bucketLimit; b++) {
				int c = counts[b];
				counts[b] = running;
				running += c;
			}

			for (int i = 0; i < n; i++) {
				int k = srcKeys[i];
				int b = (k >>> shift) & 0xFF;
				int pos = counts[b]++;
				dstKeys[pos] = k;
				dstIdx[pos] = srcIdx[i];
			}

			int[] kTmp = srcKeys;
			srcKeys = dstKeys;
			dstKeys = kTmp;

			int[] iTmp = srcIdx;
			srcIdx = dstIdx;
			dstIdx = iTmp;

			swapped = !swapped;
		}

		if (swapped) {
			System.arraycopy(srcKeys, 0, keys, 0, n);
			System.arraycopy(srcIdx, 0, indices, 0, n);
		}
	}

	private static final class SortScratch {
		int[] keys = new int[256];
		int[] indices = new int[256];
		int[] tmpKeys = new int[256];
		int[] tmpIndices = new int[256];
		final int[] counts = new int[256];
		ByteBuffer indexBuffer = ByteBuffer.allocateDirect(256 * 6 * 4).order(ByteOrder.nativeOrder());
		long[] adj = new long[0];
		int[] indeg = new int[0];
		int[] side = new int[0];
		float[] dist = new float[0];
		boolean[] done = new boolean[0];

		void ensureTopo(int n, int words) {
			if (adj.length < n * words) {
				adj = new long[TranslucentGeometryCollector.TOPO_MAX_QUADS * ((TranslucentGeometryCollector.TOPO_MAX_QUADS + 63) >>> 6)];
				if (adj.length < n * words) {
					adj = new long[n * words];
				}
			}
			if (indeg.length < n) {
				int cap = Math.max(n, TranslucentGeometryCollector.TOPO_MAX_QUADS);
				indeg = new int[cap];
				side = new int[cap];
				dist = new float[cap];
				done = new boolean[cap];
			}
		}

		void ensureCapacity(int quadCount, IndexType indexType) {
			if (keys.length < quadCount) {
				int nextCap = Integer.highestOneBit(Math.max(quadCount, 256) - 1) << 1;
				keys = new int[nextCap];
				indices = new int[nextCap];
				tmpKeys = new int[nextCap];
				tmpIndices = new int[nextCap];
			}
			int requiredBytes = quadCount * 6 * indexType.bytes;
			if (indexBuffer.capacity() < requiredBytes) {
				int nextBytes = Math.max(requiredBytes, indexBuffer.capacity() * 2);
				indexBuffer = ByteBuffer.allocateDirect(nextBytes).order(ByteOrder.nativeOrder());
			}
		}
	}
}
