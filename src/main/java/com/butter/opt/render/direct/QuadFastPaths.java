package com.butter.opt.render.direct;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexConsumer;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Text glyphs and particles written as whole quads (Sodium's {@code BakedGlyphMixin} and
 * {@code QuadParticleRenderStateMixin}). Vanilla makes four interface calls per vertex for these
 * and allocates a vector per vertex (and a quaternion per particle); here each quad is one
 * reserve and plain stores. Positions go through the same JOML calls as vanilla.
 */
public final class QuadFastPaths {
	private static final Vector3f RENDER_VECTOR = new Vector3f();
	private static final Quaternionf RENDER_QUATERNION = new Quaternionf();

	private QuadFastPaths() {
	}

	private static Vector3f vector() {
		return RenderSystem.isOnRenderThread() ? RENDER_VECTOR : new Vector3f();
	}

	/**
	 * One textured, lit quad whose corners are {@code (x_i, y_i, z)} under {@code matrix}; the
	 * corners get uvs {@code (u0,v0) (u0,v1) (u1,v1) (u1,v0)} in order, like vanilla's glyphs.
	 * Returns false (nothing written) when the consumer needs the vanilla calls.
	 */
	public static boolean glyphQuad(VertexConsumer consumer, Matrix4fc matrix,
		float x1, float y1, float x2, float y2, float x3, float y3, float x4, float y4, float z,
		int color, int light, float u0, float v0, float u1, float v1) {
		if (!DirectVertexWriter.isEnabled()) {
			return false;
		}
		DirectVertexWriter.Layout layout = DirectVertexWriter.TEXT;
		long ptr = DirectVertexWriter.begin(consumer, layout, 4);
		boolean lit = true;
		if (ptr == 0L) {
			layout = DirectVertexWriter.POSITION_TEX_COLOR;
			ptr = DirectVertexWriter.begin(consumer, layout, 4);
			lit = false;
			if (ptr == 0L) {
				DirectVertexWriter.countFallback(4);
				return false;
			}
		}
		Vector3f scratch = vector();
		textVertex(ptr, layout, lit, matrix, scratch, x1, y1, z, color, u0, v0, light);
		textVertex(ptr + layout.size, layout, lit, matrix, scratch, x2, y2, z, color, u0, v1, light);
		textVertex(ptr + 2L * layout.size, layout, lit, matrix, scratch, x3, y3, z, color, u1, v1, light);
		textVertex(ptr + 3L * layout.size, layout, lit, matrix, scratch, x4, y4, z, color, u1, v0, light);
		return true;
	}

	private static void textVertex(long ptr, DirectVertexWriter.Layout layout, boolean lit, Matrix4fc matrix, Vector3f scratch,
		float x, float y, float z, int color, float u, float v, int light) {
		matrix.transformPosition(x, y, z, scratch);
		int[] o = layout.offsets;
		DirectVertexWriter.putPosition(ptr + o[0], scratch.x(), scratch.y(), scratch.z());
		if (lit) {
			// TEXT: position, color, uv, light
			DirectVertexWriter.putColor(ptr + o[1], color);
			DirectVertexWriter.putUv(ptr + o[2], u, v);
			DirectVertexWriter.putPacked(ptr + o[3], light);
		} else {
			// POSITION_TEX_COLOR: position, uv, color
			DirectVertexWriter.putUv(ptr + o[1], u, v);
			DirectVertexWriter.putColor(ptr + o[2], color);
		}
	}

	/**
	 * Vanilla's {@code QuadParticleRenderState.renderRotatedQuad}: a camera-facing quad of half
	 * size {@code size} around {@code (x, y, z)}, rotated by {@code (qx, qy, qz, qw)}.
	 */
	public static boolean particleQuad(VertexConsumer consumer, float x, float y, float z,
		float qx, float qy, float qz, float qw, float size, float u0, float u1, float v0, float v1, int color, int light) {
		if (!DirectVertexWriter.isEnabled()) {
			return false;
		}
		DirectVertexWriter.Layout layout = DirectVertexWriter.PARTICLE;
		long ptr = DirectVertexWriter.begin(consumer, layout, 4);
		if (ptr == 0L) {
			DirectVertexWriter.countFallback(4);
			return false;
		}
		boolean renderThread = RenderSystem.isOnRenderThread();
		Quaternionf rotation = renderThread ? RENDER_QUATERNION.set(qx, qy, qz, qw) : new Quaternionf(qx, qy, qz, qw);
		Vector3f scratch = renderThread ? RENDER_VECTOR : new Vector3f();
		int size4 = layout.size;
		particleVertex(ptr, layout, rotation, scratch, x, y, z, 1.0f, -1.0f, size, u1, v1, color, light);
		particleVertex(ptr + size4, layout, rotation, scratch, x, y, z, 1.0f, 1.0f, size, u1, v0, color, light);
		particleVertex(ptr + 2L * size4, layout, rotation, scratch, x, y, z, -1.0f, 1.0f, size, u0, v0, color, light);
		particleVertex(ptr + 3L * size4, layout, rotation, scratch, x, y, z, -1.0f, -1.0f, size, u0, v1, color, light);
		return true;
	}

	private static void particleVertex(long ptr, DirectVertexWriter.Layout layout, Quaternionf rotation, Vector3f scratch,
		float x, float y, float z, float dx, float dy, float size, float u, float v, int color, int light) {
		scratch.set(dx, dy, 0.0f).rotate(rotation).mul(size).add(x, y, z);
		int[] o = layout.offsets;
		// PARTICLE: position, uv, color, light
		DirectVertexWriter.putPosition(ptr + o[0], scratch.x(), scratch.y(), scratch.z());
		DirectVertexWriter.putUv(ptr + o[1], u, v);
		DirectVertexWriter.putColor(ptr + o[2], color);
		DirectVertexWriter.putPacked(ptr + o[3], light);
	}

	/** A reusable rotation for {@code ModelPart.translateAndRotate}, which used to allocate one per part. */
	public static Quaternionf partRotation() {
		return RenderSystem.isOnRenderThread() ? PART_ROTATION : new Quaternionf();
	}

	private static final Quaternionf PART_ROTATION = new Quaternionf();
}
