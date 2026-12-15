package com.butter.opt.translucency;

import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.renderpearl.api.vertex.VertexFormatElement;
import net.minecraft.core.SectionPos;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Reads a section's translucent mesh on the meshing worker and decides how it must be sorted.
 *
 * <ul>
 *   <li>{@code NONE}: nothing to order (no quads, one quad, or every quad in one plane).</li>
 *   <li>{@code STATIC_NORMAL_RELATIVE}: every quad is axis-aligned. The correct order then depends
 *   only on which side of each face plane the camera is, so the section is resorted only when the
 *   camera crosses one of those planes. Quads on a single axis sort by distance along it; mixed
 *   axes (water next to glass) get a topological sort over the quads' bounds.</li>
 *   <li>{@code DYNAMIC}: anything else (slanted or curved modded geometry, or too many quads for
 *   the topological sort): plain centroid distance, resorted after the camera moves far enough.</li>
 * </ul>
 */
public final class TranslucentGeometryCollector {
	/** Above this the O(n^2) topological sort costs more than it saves; fall back to distance. */
	public static final int TOPO_MAX_QUADS = 192;
	private static final int MAX_PLANES_PER_AXIS = 64;
	private static final float PLANE_SNAP = 1.0f / 1024.0f;

	private TranslucentGeometryCollector() {
	}

	/**
	 * @return the section's sort data, or {@code null} if the mesh can't be read (then vanilla's
	 * own sort state is used for this section)
	 */
	public static TranslucentSectionData collectFromMeshData(long sectionNode, MeshData meshData) {
		if (meshData == null) {
			return TranslucentSectionData.none(sectionNode);
		}
		MeshData.DrawState drawState = meshData.drawState();
		if (drawState == null) {
			return TranslucentSectionData.none(sectionNode);
		}
		int quadCount = drawState.vertexCount() >> 2;
		ByteBuffer rawVerts = meshData.vertexBuffer();
		if (quadCount <= 0 || rawVerts == null) {
			return TranslucentSectionData.none(sectionNode);
		}
		IndexType indexType = drawState.indexType();
		if (quadCount == 1) {
			return new TranslucentSectionData(sectionNode, TranslucentSortType.NONE, 1, indexType, null, null, TranslucentSectionData.AXIS_NONE);
		}

		VertexFormat format = drawState.format();
		VertexFormatElement posElem = format != null ? format.getElement("Position") : null;
		if (posElem == null || posElem.format() != GpuFormat.RGB32_FLOAT) {
			return null;
		}
		int stride = format.getVertexSize();
		if (stride <= 0) {
			return null;
		}
		ByteBuffer buf = rawVerts.duplicate().order(ByteOrder.nativeOrder());
		int baseOffset = buf.position() + posElem.offset();
		if (baseOffset + ((quadCount << 2) - 1) * stride + 12 > buf.limit()) {
			return null;
		}

		float[] centroids = new float[quadCount * 3];
		// Per quad: min x,y,z then max x,y,z (section-local).
		float[] bounds = new float[quadCount * 6];
		byte[] quadAxis = new byte[quadCount];
		boolean aligned = true;
		int axisMask = 0;

		for (int q = 0; q < quadCount; q++) {
			int o = baseOffset + (q << 2) * stride;
			float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
			float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
			float sx = 0.0f, sy = 0.0f, sz = 0.0f;
			for (int v = 0; v < 4; v++) {
				int vo = o + v * stride;
				float x = buf.getFloat(vo);
				float y = buf.getFloat(vo + 4);
				float z = buf.getFloat(vo + 8);
				sx += x;
				sy += y;
				sz += z;
				minX = Math.min(minX, x);
				minY = Math.min(minY, y);
				minZ = Math.min(minZ, z);
				maxX = Math.max(maxX, x);
				maxY = Math.max(maxY, y);
				maxZ = Math.max(maxZ, z);
			}
			int c = q * 3;
			centroids[c] = sx * 0.25f;
			centroids[c + 1] = sy * 0.25f;
			centroids[c + 2] = sz * 0.25f;
			int b = q * 6;
			bounds[b] = minX;
			bounds[b + 1] = minY;
			bounds[b + 2] = minZ;
			bounds[b + 3] = maxX;
			bounds[b + 4] = maxY;
			bounds[b + 5] = maxZ;

			if (aligned) {
				// An axis-aligned quad is flat on exactly one axis.
				byte axis;
				if (maxX - minX <= PLANE_SNAP) {
					axis = 0;
				} else if (maxY - minY <= PLANE_SNAP) {
					axis = 1;
				} else if (maxZ - minZ <= PLANE_SNAP) {
					axis = 2;
				} else {
					axis = -1;
				}
				if (axis < 0) {
					aligned = false;
				} else {
					quadAxis[q] = axis;
					axisMask |= 1 << axis;
				}
			}
		}

		if (aligned) {
			float[][] localPlanes = new float[3][];
			int totalPlanes = 0;
			boolean tooMany = false;
			for (int axis = 0; axis < 3; axis++) {
				if ((axisMask & (1 << axis)) == 0) {
					localPlanes[axis] = TranslucentSectionData.EMPTY_PLANES;
					continue;
				}
				float[] planes = uniquePlanes(bounds, quadAxis, quadCount, axis);
				if (planes == null) {
					tooMany = true;
					break;
				}
				localPlanes[axis] = planes;
				totalPlanes += planes.length;
			}
			boolean singleAxis = Integer.bitCount(axisMask) == 1;
			if (!tooMany && (singleAxis || quadCount <= TOPO_MAX_QUADS)) {
				if (singleAxis && totalPlanes <= 1) {
					// Every quad in one plane: their order never matters.
					return new TranslucentSectionData(sectionNode, TranslucentSortType.NONE, quadCount, indexType, null, null, TranslucentSectionData.AXIS_NONE);
				}
				float[][] worldPlanes = new float[3][];
				int[] origin = {
					SectionPos.sectionToBlockCoord(SectionPos.x(sectionNode)),
					SectionPos.sectionToBlockCoord(SectionPos.y(sectionNode)),
					SectionPos.sectionToBlockCoord(SectionPos.z(sectionNode))
				};
				for (int axis = 0; axis < 3; axis++) {
					float[] local = localPlanes[axis];
					float[] world = local.length == 0 ? TranslucentSectionData.EMPTY_PLANES : new float[local.length];
					for (int i = 0; i < local.length; i++) {
						world[i] = origin[axis] + local[i];
					}
					worldPlanes[axis] = world;
				}
				if (singleAxis) {
					byte axis = (byte) Integer.numberOfTrailingZeros(axisMask);
					return new TranslucentSectionData(sectionNode, TranslucentSortType.STATIC_NORMAL_RELATIVE, quadCount, indexType, centroids, worldPlanes, axis);
				}
				return new TranslucentSectionData(sectionNode, TranslucentSortType.STATIC_NORMAL_RELATIVE, quadCount, indexType, centroids, worldPlanes, TranslucentSectionData.AXIS_NONE, quadAxis, bounds);
			}
		}

		return new TranslucentSectionData(sectionNode, TranslucentSortType.DYNAMIC, quadCount, indexType, centroids, null, TranslucentSectionData.AXIS_NONE);
	}

	/** Distinct plane coordinates of the quads flat on {@code axis}, ascending; null if too many. */
	private static float[] uniquePlanes(float[] bounds, byte[] quadAxis, int quadCount, int axis) {
		float[] tmp = new float[Math.min(quadCount, MAX_PLANES_PER_AXIS + 1)];
		int n = 0;
		for (int q = 0; q < quadCount; q++) {
			if (quadAxis[q] != axis) {
				continue;
			}
			float p = bounds[q * 6 + axis];
			boolean found = false;
			for (int i = 0; i < n; i++) {
				if (Math.abs(tmp[i] - p) <= PLANE_SNAP) {
					found = true;
					break;
				}
			}
			if (!found) {
				if (n >= MAX_PLANES_PER_AXIS) {
					return null;
				}
				tmp[n++] = p;
			}
		}
		Arrays.sort(tmp, 0, n);
		return Arrays.copyOf(tmp, n);
	}
}
