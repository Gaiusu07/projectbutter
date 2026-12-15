package com.butter.api.vulkan;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import java.util.Objects;

/**
 * Describes an extra terrain pass drawn from Butter's resident geometry with a camera other than
 * the player's: a shadow map cascade, a reflection, a cubemap face.
 *
 * <p>Usage, from a shader backend, once per pass and frame:
 * <pre>{@code
 * TerrainPassRequest req = TerrainPassRequest.builder("shadow-cascade-0")
 *     .origin(lightOriginX, lightOriginY, lightOriginZ)
 *     .cullMatrix(lightViewProjection)          // relative to origin
 *     .orthographicViewDirection(sunDirection)  // optional, enables face culling
 *     .layers(ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT)
 *     .pipeline(myShadowTerrainPipeline)
 *     .build();
 * PreparedTerrainPass pass = ButterVulkanApi.getInstance().prepareTerrainPass(req); // no render pass open
 * try (RenderPass rp = encoder.createRenderPass(...shadow map...)) {
 *     pass.draw(rp);
 * }
 * }</pre>
 *
 * <p>The pipeline must use Butter's terrain vertex layout: vertex buffer 0 is the {@code BLOCK}
 * format with section-local positions, vertex buffer 1 is a per-instance {@code ChunkSectionInfo}
 * ({@code ivec3 origin, float visibility}). Translate with {@code origin - passOrigin} in the shader.
 */
public final class TerrainPassRequest {
	/**
	 * Which faces to keep when an orthographic view direction is given. Defaults to {@link #ALL}: a
	 * shadow map usually wants every face (thin walls leak light otherwise), so culling is opt-in.
	 */
	public enum FaceFilter {
		/** Draw every face (Butter does no face culling for this pass). */
		ALL,
		/** Draw only faces turned toward the view (fewer quads; fine for thick geometry). */
		TOWARD_VIEW,
		/** Draw only faces turned away from the view (front-face culling against shadow acne). */
		AWAY_FROM_VIEW
	}

	private final String label;
	private final double originX;
	private final double originY;
	private final double originZ;
	private final Matrix4fc cullMatrix;
	private final Vector3fc viewDirection;
	private final FaceFilter faceFilter;
	private final float maxDistanceBlocks;
	private final ChunkSectionLayer[] layers;
	private final RenderPipeline pipeline;
	private final GpuBufferSlice terrainUniform;
	private final GpuTextureView blockAtlas;
	private final GpuSampler blockAtlasSampler;
	private final GpuTextureView lightmap;

	private TerrainPassRequest(Builder b) {
		this.label = b.label;
		this.originX = b.originX;
		this.originY = b.originY;
		this.originZ = b.originZ;
		this.cullMatrix = b.cullMatrix != null ? new Matrix4f(b.cullMatrix) : null;
		this.viewDirection = b.viewDirection != null ? new Vector3f(b.viewDirection).normalize() : null;
		this.faceFilter = b.viewDirection != null ? b.faceFilter : FaceFilter.ALL;
		this.maxDistanceBlocks = b.maxDistanceBlocks;
		this.layers = b.layers.clone();
		this.pipeline = b.pipeline;
		this.terrainUniform = b.terrainUniform;
		this.blockAtlas = b.blockAtlas;
		this.blockAtlasSampler = b.blockAtlasSampler;
		this.lightmap = b.lightmap;
	}

	public static Builder builder(String label) {
		return new Builder(label);
	}

	public String label() { return label; }
	public double originX() { return originX; }
	public double originY() { return originY; }
	public double originZ() { return originZ; }
	/** View-projection used for section culling, relative to the origin; {@code null} keeps every loaded section. */
	public Matrix4fc cullMatrix() { return cullMatrix; }
	/** Normalized view direction of an orthographic pass, or {@code null}. */
	public Vector3fc viewDirection() { return viewDirection; }
	public FaceFilter faceFilter() { return faceFilter; }
	/** Horizontal distance limit from the origin in blocks; 0 means no limit. */
	public float maxDistanceBlocks() { return maxDistanceBlocks; }
	public ChunkSectionLayer[] layers() { return layers.clone(); }
	/** Pipeline to draw with; {@code null} uses the layer's vanilla multi-draw pipeline. */
	public RenderPipeline pipeline() { return pipeline; }
	/** {@code TerrainUniform} to bind; {@code null} leaves binding to the caller. */
	public GpuBufferSlice terrainUniform() { return terrainUniform; }
	public GpuTextureView blockAtlas() { return blockAtlas; }
	public GpuSampler blockAtlasSampler() { return blockAtlasSampler; }
	public GpuTextureView lightmap() { return lightmap; }

	public static final class Builder {
		private final String label;
		private double originX;
		private double originY;
		private double originZ;
		private Matrix4fc cullMatrix;
		private Vector3fc viewDirection;
		private FaceFilter faceFilter = FaceFilter.ALL;
		private float maxDistanceBlocks;
		private ChunkSectionLayer[] layers = { ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT };
		private RenderPipeline pipeline;
		private GpuBufferSlice terrainUniform;
		private GpuTextureView blockAtlas;
		private GpuSampler blockAtlasSampler;
		private GpuTextureView lightmap;

		private Builder(String label) {
			this.label = Objects.requireNonNull(label, "label");
		}

		public Builder origin(double x, double y, double z) {
			this.originX = x;
			this.originY = y;
			this.originZ = z;
			return this;
		}

		public Builder cullMatrix(Matrix4fc viewProjectionRelativeToOrigin) {
			this.cullMatrix = viewProjectionRelativeToOrigin;
			return this;
		}

		public Builder orthographicViewDirection(Vector3fc direction) {
			this.viewDirection = direction;
			return this;
		}

		public Builder faceFilter(FaceFilter filter) {
			this.faceFilter = Objects.requireNonNull(filter, "filter");
			return this;
		}

		public Builder maxDistanceBlocks(float blocks) {
			this.maxDistanceBlocks = Math.max(0.0f, blocks);
			return this;
		}

		public Builder layers(ChunkSectionLayer... layers) {
			this.layers = Objects.requireNonNull(layers, "layers").clone();
			return this;
		}

		public Builder pipeline(RenderPipeline pipeline) {
			this.pipeline = pipeline;
			return this;
		}

		/** Binds {@code TerrainUniform}, {@code Sampler0} and {@code Sampler2} for the caller, as the main pass does. */
		public Builder standardBindings(
			GpuBufferSlice terrainUniform,
			GpuTextureView blockAtlas,
			GpuSampler blockAtlasSampler,
			GpuTextureView lightmap
		) {
			this.terrainUniform = terrainUniform;
			this.blockAtlas = blockAtlas;
			this.blockAtlasSampler = blockAtlasSampler;
			this.lightmap = lightmap;
			return this;
		}

		public TerrainPassRequest build() {
			return new TerrainPassRequest(this);
		}
	}
}
