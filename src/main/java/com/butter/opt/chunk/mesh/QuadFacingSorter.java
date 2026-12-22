package com.butter.opt.chunk.mesh;

import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.renderpearl.api.vertex.VertexFormatElement;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.Direction;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.Map;

/**
 * Reorders the quads of an opaque/cutout section layer so quads facing the same axis-aligned
 * direction are contiguous, Sodium style. At draw time a whole group is skipped when the camera
 * is behind every face in it (the GPU would cull those back faces anyway, but only after vertex
 * processing), which on typical terrain removes close to half the triangles.
 *
 * <p>Group order: {@code 0} = unassigned (tilted, non-planar or non-axis quads, always drawn),
 * then {@code 1 + Direction.ordinal()}. A quad's facing comes from its winding (counter-clockwise
 * front, as the terrain pipelines cull), so it is exactly the side the GPU would keep.
 *
 * <p>Runs on chunk build workers, in place on the {@link MeshData}'s vertex buffer. Layers with an
 * index buffer (translucent, sorted) are left alone.
 */
public final class QuadFacingSorter {
	public static final int GROUP_COUNT = 7;
	private static final Direction[] DIRECTIONS = Direction.values();
	public static final int UNASSIGNED = 0;
	private static final float AXIS_EPSILON = 1.0e-4f;

	/**
	 * Quad counts per group, in group order, and for each direction the plane nearest to "behind":
	 * for UP/SOUTH/EAST the lowest face plane, for DOWN/NORTH/WEST the highest, section-local.
	 */
	public record Groups(int[] quadCounts, float[] planes) {
		public int totalQuads() {
			int total = 0;
			for (int c : quadCounts) {
				total += c;
			}
			return total;
		}
	}

	private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

	private QuadFacingSorter() {
	}

	/**
	 * Groups every opaque/cutout layer of freshly compiled results (worker thread) and records the
	 * groups on them. A failure leaves that layer ungrouped, which only means it is drawn whole.
	 */
	public static void applyToResults(SectionCompiler.Results results) {
		if (results == null || results.renderedLayers == null || !((Object) results instanceof FacingGroupsHolder holder)) {
			return;
		}
		com.butter.config.ButterConfig config = com.butter.config.ButterConfigManager.get();
		if (!config.general.modEnabled || !config.visibility.directionalFaceCulling) {
			return;
		}
		for (Map.Entry<ChunkSectionLayer, MeshData> entry : results.renderedLayers.entrySet()) {
			ChunkSectionLayer layer = entry.getKey();
			if (layer == null || layer.translucent()) {
				continue;
			}
			try {
				Groups groups = sortInPlace(entry.getValue(), holder.butter$materialIds().get(layer));
				if (groups != null) {
					holder.butter$facingGroups().put(layer, groups);
				}
			} catch (Throwable t) {
				com.butter.core.ButterClientMod.LOGGER.debug("[Butter] Quad facing sort skipped.", t);
			}
		}
	}

	/** Sorts {@code mesh} in place; {@code null} when it can't be grouped (left untouched then). */
	public static Groups sortInPlace(MeshData mesh) {
		return sortInPlace(mesh, null);
	}

	/** As {@link #sortInPlace(MeshData)}, also reordering {@code quadIds} (one per quad) the same way. */
	public static Groups sortInPlace(MeshData mesh, int[] quadIds) {
		if (mesh == null || mesh.indexBuffer() != null) {
			return null;
		}
		MeshData.DrawState state = mesh.drawState();
		VertexFormat format = state.format();
		VertexFormatElement position = format != null ? format.getElement("Position") : null;
		if (position != null && position.format() != GpuFormat.RGB32_FLOAT) {
			return null;
		}
		if (position == null) {
			return null;
		}
		int vertexCount = state.vertexCount();
		if (vertexCount < 8 || (vertexCount & 3) != 0) {
			return null;
		}
		int stride = format.getVertexSize();
		int quadStride = stride * 4;
		int quadCount = vertexCount >> 2;
		ByteBuffer buffer = mesh.vertexBuffer();
		if (buffer == null || !buffer.isDirect() || buffer.remaining() < quadCount * quadStride) {
			return null;
		}
		long base = MemoryUtil.memAddress(buffer);
		int posOffset = position.offset();

		Scratch scratch = SCRATCH.get();
		byte[] facing = scratch.facing(quadCount);
		int[] counts = new int[GROUP_COUNT];
		float[] planes = new float[6];
		for (int d = 0; d < 6; d++) {
			planes[d] = isPositive(d) ? Float.POSITIVE_INFINITY : Float.NEGATIVE_INFINITY;
		}

		boolean anyAssigned = false;
		for (int q = 0; q < quadCount; q++) {
			long p = base + (long) q * quadStride + posOffset;
			float x0 = MemoryUtil.memGetFloat(p), y0 = MemoryUtil.memGetFloat(p + 4), z0 = MemoryUtil.memGetFloat(p + 8);
			p += stride;
			float x1 = MemoryUtil.memGetFloat(p), y1 = MemoryUtil.memGetFloat(p + 4), z1 = MemoryUtil.memGetFloat(p + 8);
			p += stride;
			float x2 = MemoryUtil.memGetFloat(p), y2 = MemoryUtil.memGetFloat(p + 4), z2 = MemoryUtil.memGetFloat(p + 8);
			p += stride;
			float x3 = MemoryUtil.memGetFloat(p), y3 = MemoryUtil.memGetFloat(p + 4), z3 = MemoryUtil.memGetFloat(p + 8);

			int group = classify(x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3);
			facing[q] = (byte) group;
			counts[group]++;
			if (group != UNASSIGNED) {
				anyAssigned = true;
				int d = group - 1;
				float plane = planeOf(d, x0, y0, z0);
				planes[d] = isPositive(d) ? Math.min(planes[d], plane) : Math.max(planes[d], plane);
			}
		}
		if (!anyAssigned) {
			return null;
		}

		// Scatter into a scratch copy grouped by facing, then copy back.
		int bytes = quadCount * quadStride;
		long tmp = scratch.buffer(bytes);
		int[] cursor = new int[GROUP_COUNT];
		int running = 0;
		for (int g = 0; g < GROUP_COUNT; g++) {
			cursor[g] = running;
			running += counts[g];
		}
		int[] idsIn = quadIds != null && quadIds.length == quadCount ? quadIds.clone() : null;
		for (int q = 0; q < quadCount; q++) {
			int dst = cursor[facing[q]]++;
			MemoryUtil.memCopy(base + (long) q * quadStride, tmp + (long) dst * quadStride, quadStride);
			if (idsIn != null) {
				quadIds[dst] = idsIn[q];
			}
		}
		MemoryUtil.memCopy(tmp, base, bytes);
		return new Groups(counts, planes);
	}

	private static boolean isPositive(int dirOrdinal) {
		return dirOrdinal == Direction.UP.ordinal()
			|| dirOrdinal == Direction.SOUTH.ordinal()
			|| dirOrdinal == Direction.EAST.ordinal();
	}

	private static float planeOf(int dirOrdinal, float x, float y, float z) {
		Direction dir = DIRECTIONS[dirOrdinal];
		return switch (dir.getAxis()) {
			case X -> x;
			case Y -> y;
			case Z -> z;
		};
	}

	/** Group of a quad: its axis-aligned facing when planar and axis-aligned, else unassigned. */
	private static int classify(
		float x0, float y0, float z0,
		float x1, float y1, float z1,
		float x2, float y2, float z2,
		float x3, float y3, float z3
	) {
		// Normal from the diagonals: same orientation as the counter-clockwise winding's normal.
		float ax = x2 - x0, ay = y2 - y0, az = z2 - z0;
		float bx = x3 - x1, by = y3 - y1, bz = z3 - z1;
		float nx = ay * bz - az * by;
		float ny = az * bx - ax * bz;
		float nz = ax * by - ay * bx;
		float anx = Math.abs(nx), any = Math.abs(ny), anz = Math.abs(nz);
		float len = anx + any + anz;
		if (len < 1.0e-8f) {
			return UNASSIGNED;
		}
		if (anx > any && anx > anz) {
			if (any + anz > AXIS_EPSILON * len || !same(x0, x1, x2, x3)) {
				return UNASSIGNED;
			}
			return 1 + (nx > 0 ? Direction.EAST : Direction.WEST).ordinal();
		}
		if (any > anz) {
			if (anx + anz > AXIS_EPSILON * len || !same(y0, y1, y2, y3)) {
				return UNASSIGNED;
			}
			return 1 + (ny > 0 ? Direction.UP : Direction.DOWN).ordinal();
		}
		if (anx + any > AXIS_EPSILON * len || !same(z0, z1, z2, z3)) {
			return UNASSIGNED;
		}
		return 1 + (nz > 0 ? Direction.SOUTH : Direction.NORTH).ordinal();
	}

	private static boolean same(float a, float b, float c, float d) {
		return Math.abs(a - b) <= AXIS_EPSILON && Math.abs(a - c) <= AXIS_EPSILON && Math.abs(a - d) <= AXIS_EPSILON;
	}

	private static final class Scratch {
		private byte[] facing = new byte[4096];
		private long address = 0L;
		private int capacity = 0;

		byte[] facing(int quads) {
			if (facing.length < quads) {
				facing = new byte[Math.max(quads, facing.length * 2)];
			}
			return facing;
		}

		long buffer(int bytes) {
			if (capacity < bytes) {
				if (address != 0L) {
					MemoryUtil.nmemFree(address);
				}
				capacity = Math.max(bytes, capacity * 2);
				address = MemoryUtil.nmemAlloc(capacity);
			}
			return address;
		}
	}
}
