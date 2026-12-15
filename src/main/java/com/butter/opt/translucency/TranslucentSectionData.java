package com.butter.opt.translucency;

import com.mojang.renderpearl.api.pipeline.IndexType;

import java.util.Arrays;

/**
 * Per-section translucent geometry facts gathered on the meshing worker: how it has to be sorted,
 * the quad centroids to sort by, and the face planes whose crossing changes the correct order.
 *
 * <p>For a section whose translucent quads are all axis-aligned, the back-to-front order of the
 * visible quads can only change when the camera crosses the plane of one of them (that is when a
 * face turns toward or away from the camera). So it is resorted only on such a crossing, tracked
 * here as a packed "plane cell" of the camera; between crossings nothing is resorted at all.
 */
public final class TranslucentSectionData {
	public static final float[] EMPTY_PLANES = new float[0];
	public static final long UNSET_CELL = Long.MIN_VALUE;
	/** {@link #sortAxis()} when quads are sorted by full 3D distance. */
	public static final byte AXIS_NONE = -1;

	private final long sectionNode;
	private final TranslucentSortType sortType;
	private final int quadCount;
	private final IndexType indexType;
	private final float[] centroids;
	/** World-space face planes per axis (x, y, z), sorted ascending; empty when that axis has none. */
	private final float[][] planes;
	private final byte sortAxis;
	/** Topological sort input (mixed-axis aligned sections only), else null. */
	private final byte[] quadAxis;
	private final float[] bounds;

	private volatile long lastPlaneCell = UNSET_CELL;

	public TranslucentSectionData(
		long sectionNode,
		TranslucentSortType sortType,
		int quadCount,
		IndexType indexType,
		float[] centroids,
		float[][] planes,
		byte sortAxis
	) {
		this(sectionNode, sortType, quadCount, indexType, centroids, planes, sortAxis, null, null);
	}

	public TranslucentSectionData(
		long sectionNode,
		TranslucentSortType sortType,
		int quadCount,
		IndexType indexType,
		float[] centroids,
		float[][] planes,
		byte sortAxis,
		byte[] quadAxis,
		float[] bounds
	) {
		this.sectionNode = sectionNode;
		this.sortType = sortType;
		this.quadCount = quadCount;
		this.indexType = indexType != null ? indexType : IndexType.SHORT;
		this.centroids = centroids;
		this.planes = planes != null ? planes : new float[][] {EMPTY_PLANES, EMPTY_PLANES, EMPTY_PLANES};
		this.sortAxis = sortAxis;
		this.quadAxis = quadAxis;
		this.bounds = bounds;
	}

	public static TranslucentSectionData none(long sectionNode) {
		return new TranslucentSectionData(sectionNode, TranslucentSortType.NONE, 0, IndexType.SHORT, null, null, AXIS_NONE);
	}

	public long sectionNode() {
		return sectionNode;
	}

	public TranslucentSortType sortType() {
		return sortType;
	}

	public int quadCount() {
		return quadCount;
	}

	public IndexType indexType() {
		return indexType;
	}

	public float[] centroids() {
		return centroids;
	}

	/**
	 * The axis to measure distance along when every quad is perpendicular to it (exact back-to-front
	 * order for such sections), or {@link #AXIS_NONE} for full 3D centroid distance.
	 */
	public byte sortAxis() {
		return sortAxis;
	}

	/** Per-quad flat axis (0..2) for the topological sort, or null when it is not used. */
	public byte[] quadAxis() {
		return quadAxis;
	}

	/** Per-quad section-local bounds (min xyz, max xyz) for the topological sort, or null. */
	public float[] bounds() {
		return bounds;
	}

	public boolean usesTopoSort() {
		return quadAxis != null && bounds != null;
	}

	/** Whether a camera plane crossing can change this section's order. */
	public boolean hasTriggers() {
		return planes[0].length + planes[1].length + planes[2].length > 0;
	}

	public int triggerPlaneCount() {
		return planes[0].length + planes[1].length + planes[2].length;
	}

	public long getLastPlaneCell() {
		return lastPlaneCell;
	}

	public void setLastPlaneCell(long cell) {
		this.lastPlaneCell = cell;
	}

	/**
	 * The camera's cell in the grid the face planes cut space into: per axis, how many planes lie
	 * below the camera, packed 21 bits each. Two positions with the same cell see the same faces.
	 */
	public long computePlaneCell(double camX, double camY, double camZ) {
		return countBelow(planes[0], camX) | (countBelow(planes[1], camY) << 21) | (countBelow(planes[2], camZ) << 42);
	}

	private static long countBelow(float[] sorted, double coord) {
		if (sorted.length == 0) {
			return 0L;
		}
		int i = Arrays.binarySearch(sorted, (float) coord);
		return i >= 0 ? i + 1 : -(i + 1);
	}
}
