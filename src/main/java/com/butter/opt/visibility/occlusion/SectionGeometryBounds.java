package com.butter.opt.visibility.occlusion;

import com.butter.opt.chunk.mesh.FacingGroupsHolder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

/**
 * Tight box around a compiled section's geometry, in whole blocks relative to the section origin,
 * for occlusion tests (a section holding only a floor is tested as a thin slab, not a 16-block
 * cube). Computed on the build worker from vanilla-layout vertices, before compaction.
 *
 * <p>Packed in a long, 6 bits per bound, each stored as {@code value + 8} over {@code [-8, 24]}
 * (models may reach outside their section). 0 means unknown: test the whole section.
 */
public final class SectionGeometryBounds {
	public static final long UNKNOWN = 0L;
	private static final int STRIDE = DefaultVertexFormat.BLOCK.getVertexSize();
	private static final int POS = DefaultVertexFormat.BLOCK.getElement("Position").offset();

	private SectionGeometryBounds() {
	}

	/** Worker step: stores the bounds of every rendered layer together on the results. */
	public static void compute(SectionCompiler.Results results) {
		if (results == null || results.renderedLayers == null || results.renderedLayers.isEmpty()
			|| !((Object) results instanceof FacingGroupsHolder holder)) {
			return;
		}
		float minX = Float.POSITIVE_INFINITY;
		float minY = Float.POSITIVE_INFINITY;
		float minZ = Float.POSITIVE_INFINITY;
		float maxX = Float.NEGATIVE_INFINITY;
		float maxY = Float.NEGATIVE_INFINITY;
		float maxZ = Float.NEGATIVE_INFINITY;
		for (MeshData mesh : results.renderedLayers.values()) {
			if (mesh == null || mesh.drawState().format() != DefaultVertexFormat.BLOCK) {
				// A layout this cannot read: the whole section stays the test box.
				holder.butter$setGeometryBounds(UNKNOWN);
				return;
			}
			int count = mesh.drawState().vertexCount();
			ByteBuffer buffer = mesh.vertexBuffer();
			if (count <= 0 || buffer.remaining() < (long) count * STRIDE) {
				continue;
			}
			long addr = MemoryUtil.memAddress(buffer) + POS;
			for (int i = 0; i < count; i++) {
				long p = addr + (long) i * STRIDE;
				float x = MemoryUtil.memGetFloat(p);
				float y = MemoryUtil.memGetFloat(p + 4);
				float z = MemoryUtil.memGetFloat(p + 8);
				if (x < minX) minX = x;
				if (x > maxX) maxX = x;
				if (y < minY) minY = y;
				if (y > maxY) maxY = y;
				if (z < minZ) minZ = z;
				if (z > maxZ) maxZ = z;
			}
		}
		if (minX > maxX) {
			holder.butter$setGeometryBounds(UNKNOWN);
			return;
		}
		holder.butter$setGeometryBounds(pack(
			(int) Math.floor(minX), (int) Math.floor(minY), (int) Math.floor(minZ),
			(int) Math.ceil(maxX), (int) Math.ceil(maxY), (int) Math.ceil(maxZ)
		));
	}

	static long pack(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
		return field(minX, 0) | field(minY, 6) | field(minZ, 12) | field(maxX, 18) | field(maxY, 24) | field(maxZ, 30)
			| (1L << 36); // marks the value as known even when every field is 0
	}

	private static long field(int value, int shift) {
		int stored = Math.max(0, Math.min(32, value + 8));
		return (long) stored << shift;
	}

	/** Bound {@code index} (0..5: min x, y, z, max x, y, z) in blocks from the section origin. */
	public static int get(long packed, int index) {
		return (int) ((packed >>> (index * 6)) & 63L) - 8;
	}
}
