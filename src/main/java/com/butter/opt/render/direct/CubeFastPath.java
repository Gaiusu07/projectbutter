package com.butter.opt.render.direct;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.geom.ModelPart;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import java.util.concurrent.atomic.LongAdder;

/**
 * Entity model cubes ({@code ModelPart.Cube.compile}), after Sodium's {@code EntityRenderer}.
 *
 * <p>Vanilla transforms each of a cube's 24 face vertices by the pose matrix and hands them to the
 * consumer one call at a time. A box has only 8 distinct corners, so they are transformed once
 * and shared by the faces (same JOML calls, so the same values), and when the consumer is a plain
 * {@code BufferBuilder} the whole cube is written to its memory in one go.
 *
 * <p>The corner table is built from the cube's own polygons (not its size), so cubes a mod built
 * or edited still work; any cube whose faces are not quads over at most 8 corners, or whose
 * polygons were swapped since, falls back to vanilla.
 */
public final class CubeFastPath {
	static final LongAdder CUBES = new LongAdder();
	static final LongAdder FALLBACK_CUBES = new LongAdder();

	/** Marks a cube that can't take the fast path (kept per polygon array, which a cube never replaces). */
	public record Unsupported(ModelPart.Polygon[] polygons) {
	}

	private static final float[] RENDER_CORNERS = new float[24];
	private static final Vector3f RENDER_SCRATCH = new Vector3f();

	private CubeFastPath() {
	}

	/**
	 * Renders {@code polygons} like vanilla's {@code Cube.compile} and returns the geometry cache
	 * to keep for the cube; an {@link Unsupported} result means nothing was drawn and vanilla must
	 * render the cube.
	 */
	public static Object render(Object cached, ModelPart.Polygon[] polygons, PoseStack.Pose pose, VertexConsumer consumer, int light, int overlay, int color) {
		Geometry geometry;
		if (cached instanceof Geometry g && g.matches(polygons)) {
			geometry = g;
		} else if (cached instanceof Unsupported u && u.polygons() == polygons) {
			FALLBACK_CUBES.increment();
			return cached;
		} else {
			Object built = Geometry.build(polygons);
			if (!(built instanceof Geometry g)) {
				FALLBACK_CUBES.increment();
				return new Unsupported(polygons);
			}
			geometry = g;
		}

		boolean renderThread = RenderSystem.isOnRenderThread();
		float[] corners = renderThread ? RENDER_CORNERS : new float[24];
		Vector3f scratch = renderThread ? RENDER_SCRATCH : new Vector3f();
		Matrix4f matrix = pose.pose();
		float[] local = geometry.corners;
		for (int c = 0, n = geometry.cornerCount * 3; c < n; c += 3) {
			matrix.transformPosition(local[c], local[c + 1], local[c + 2], scratch);
			corners[c] = scratch.x();
			corners[c + 1] = scratch.y();
			corners[c + 2] = scratch.z();
		}

		int faces = geometry.normals.length;
		int[] index = geometry.cornerIndex;
		float[] uv = geometry.uv;
		int vertexCount = faces * 4;
		DirectVertexWriter.Layout layout = DirectVertexWriter.ENTITY;
		long ptr = DirectVertexWriter.begin(consumer, layout, vertexCount);
		if (ptr != 0L) {
			int[] o = layout.offsets;
			int size = layout.size;
			for (int f = 0; f < faces; f++) {
				pose.transformNormal(geometry.normals[f], scratch);
				float nx = scratch.x();
				float ny = scratch.y();
				float nz = scratch.z();
				for (int k = 0; k < 4; k++) {
					int v = f * 4 + k;
					int c = index[v] * 3;
					DirectVertexWriter.putPosition(ptr + o[0], corners[c], corners[c + 1], corners[c + 2]);
					DirectVertexWriter.putColor(ptr + o[1], color);
					DirectVertexWriter.putUv(ptr + o[2], uv[v * 2], uv[v * 2 + 1]);
					DirectVertexWriter.putPacked(ptr + o[3], overlay);
					DirectVertexWriter.putPacked(ptr + o[4], light);
					DirectVertexWriter.putNormal(ptr + o[5], nx, ny, nz);
					ptr += size;
				}
			}
		} else {
			for (int f = 0; f < faces; f++) {
				pose.transformNormal(geometry.normals[f], scratch);
				float nx = scratch.x();
				float ny = scratch.y();
				float nz = scratch.z();
				for (int k = 0; k < 4; k++) {
					int v = f * 4 + k;
					int c = index[v] * 3;
					consumer.addVertex(corners[c], corners[c + 1], corners[c + 2], color, uv[v * 2], uv[v * 2 + 1], overlay, light, nx, ny, nz);
				}
			}
			DirectVertexWriter.countFallback(vertexCount);
		}
		CUBES.increment();
		return geometry;
	}

	/** The cube's distinct corners and, per face vertex, which corner and which uv it uses. */
	static final class Geometry {
		final ModelPart.Polygon[] polygons;
		final ModelPart.Vertex[] vertices;
		final float[] corners;
		final int cornerCount;
		final int[] cornerIndex;
		final float[] uv;
		final Vector3fc[] normals;

		private Geometry(ModelPart.Polygon[] polygons, ModelPart.Vertex[] vertices, float[] corners, int cornerCount, int[] cornerIndex, float[] uv, Vector3fc[] normals) {
			this.polygons = polygons;
			this.vertices = vertices;
			this.corners = corners;
			this.cornerCount = cornerCount;
			this.cornerIndex = cornerIndex;
			this.uv = uv;
			this.normals = normals;
		}

		/** Same polygon and vertex objects as when built (mods may swap entries of these arrays). */
		boolean matches(ModelPart.Polygon[] current) {
			if (current.length != polygons.length) {
				return false;
			}
			int v = 0;
			for (int f = 0; f < current.length; f++) {
				ModelPart.Polygon polygon = current[f];
				if (polygon != polygons[f]) {
					return false;
				}
				ModelPart.Vertex[] pv = polygon.vertices();
				if (pv.length != 4) {
					return false;
				}
				for (int k = 0; k < 4; k++) {
					if (pv[k] != vertices[v++]) {
						return false;
					}
				}
			}
			return true;
		}

		static Object build(ModelPart.Polygon[] polygons) {
			if (polygons == null) {
				return null;
			}
			int faces = polygons.length;
			float[] corners = new float[24];
			int cornerCount = 0;
			int[] cornerIndex = new int[faces * 4];
			float[] uv = new float[faces * 8];
			Vector3fc[] normals = new Vector3fc[faces];
			ModelPart.Vertex[] vertices = new ModelPart.Vertex[faces * 4];
			for (int f = 0; f < faces; f++) {
				ModelPart.Polygon polygon = polygons[f];
				if (polygon == null || polygon.vertices() == null || polygon.vertices().length != 4 || polygon.normal() == null) {
					return null;
				}
				normals[f] = polygon.normal();
				for (int k = 0; k < 4; k++) {
					ModelPart.Vertex vertex = polygon.vertices()[k];
					if (vertex == null) {
						return null;
					}
					int v = f * 4 + k;
					vertices[v] = vertex;
					float x = vertex.worldX();
					float y = vertex.worldY();
					float z = vertex.worldZ();
					int found = -1;
					for (int c = 0; c < cornerCount; c++) {
						if (Float.floatToRawIntBits(corners[c * 3]) == Float.floatToRawIntBits(x)
							&& Float.floatToRawIntBits(corners[c * 3 + 1]) == Float.floatToRawIntBits(y)
							&& Float.floatToRawIntBits(corners[c * 3 + 2]) == Float.floatToRawIntBits(z)) {
							found = c;
							break;
						}
					}
					if (found < 0) {
						if (cornerCount == 8) {
							return null;
						}
						found = cornerCount++;
						corners[found * 3] = x;
						corners[found * 3 + 1] = y;
						corners[found * 3 + 2] = z;
					}
					cornerIndex[v] = found;
					uv[v * 2] = vertex.u();
					uv[v * 2 + 1] = vertex.v();
				}
			}
			return new Geometry(polygons.clone(), vertices, corners, cornerCount, cornerIndex, uv, normals);
		}
	}
}
