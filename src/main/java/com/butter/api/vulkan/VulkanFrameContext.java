package com.butter.api.vulkan;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.util.Objects;

/**
 * Immutable snapshot of camera matrices, position, timing, and environment state
 * passed to {@link RenderPhaseListener} callbacks.
 */
public final class VulkanFrameContext {
	private static final Matrix4fc IDENTITY = new Matrix4f();

	private final Matrix4fc modelViewMatrix;
	private final Matrix4fc projectionMatrix;
	private final Matrix4fc inverseModelViewMatrix;
	private final Matrix4fc inverseProjectionMatrix;
	private final double cameraX;
	private final double cameraY;
	private final double cameraZ;
	private final long worldTimeTicks;
	private final float frameTimeCounterSeconds;
	private final float tickDelta;
	private final int frameIndex;
	private final int viewportWidth;
	private final int viewportHeight;
	private final boolean shadowPassActive;
	private final boolean underwater;
	private final float rainStrength;
	private final String dimensionId;
	private final int renderRegionCount;
	private final boolean multiDrawIndirect;

	private VulkanFrameContext(Builder builder) {
		this.modelViewMatrix = builder.modelViewMatrix;
		this.projectionMatrix = builder.projectionMatrix;
		this.inverseModelViewMatrix = builder.inverseModelViewMatrix != null
			? builder.inverseModelViewMatrix
			: new Matrix4f(this.modelViewMatrix).invert();
		this.inverseProjectionMatrix = builder.inverseProjectionMatrix != null
			? builder.inverseProjectionMatrix
			: new Matrix4f(this.projectionMatrix).invert();
		this.cameraX = builder.cameraX;
		this.cameraY = builder.cameraY;
		this.cameraZ = builder.cameraZ;
		this.worldTimeTicks = builder.worldTimeTicks;
		this.frameTimeCounterSeconds = builder.frameTimeCounterSeconds;
		this.tickDelta = builder.tickDelta;
		this.frameIndex = builder.frameIndex;
		this.viewportWidth = builder.viewportWidth;
		this.viewportHeight = builder.viewportHeight;
		this.shadowPassActive = builder.shadowPassActive;
		this.underwater = builder.underwater;
		this.rainStrength = builder.rainStrength;
		this.dimensionId = builder.dimensionId;
		this.renderRegionCount = builder.renderRegionCount;
		this.multiDrawIndirect = builder.multiDrawIndirect;
	}

	public static Builder builder() {
		return new Builder();
	}

	public Matrix4fc modelViewMatrix() {
		return modelViewMatrix;
	}

	public Matrix4fc projectionMatrix() {
		return projectionMatrix;
	}

	public Matrix4fc inverseModelViewMatrix() {
		return inverseModelViewMatrix;
	}

	public Matrix4fc inverseProjectionMatrix() {
		return inverseProjectionMatrix;
	}

	public double cameraX() {
		return cameraX;
	}

	public double cameraY() {
		return cameraY;
	}

	public double cameraZ() {
		return cameraZ;
	}

	public long worldTimeTicks() {
		return worldTimeTicks;
	}

	public float frameTimeCounterSeconds() {
		return frameTimeCounterSeconds;
	}

	public float tickDelta() {
		return tickDelta;
	}

	public int frameIndex() {
		return frameIndex;
	}

	public int viewportWidth() {
		return viewportWidth;
	}

	public int viewportHeight() {
		return viewportHeight;
	}

	public boolean shadowPassActive() {
		return shadowPassActive;
	}

	public boolean underwater() {
		return underwater;
	}

	public float rainStrength() {
		return rainStrength;
	}

	public String dimensionId() {
		return dimensionId;
	}

	public int renderRegionCount() {
		return renderRegionCount;
	}

	public boolean multiDrawIndirect() {
		return multiDrawIndirect;
	}

	public static final class Builder {
		private Matrix4fc modelViewMatrix = IDENTITY;
		private Matrix4fc projectionMatrix = IDENTITY;
		private Matrix4fc inverseModelViewMatrix;
		private Matrix4fc inverseProjectionMatrix;
		private double cameraX;
		private double cameraY;
		private double cameraZ;
		private long worldTimeTicks;
		private float frameTimeCounterSeconds;
		private float tickDelta;
		private int frameIndex;
		private int viewportWidth;
		private int viewportHeight;
		private boolean shadowPassActive;
		private boolean underwater;
		private float rainStrength;
		private String dimensionId = "minecraft:overworld";
		private int renderRegionCount = 0;
		private boolean multiDrawIndirect = false;

		private Builder() {
		}

		public Builder modelViewMatrix(Matrix4fc matrix) {
			this.modelViewMatrix = new Matrix4f(Objects.requireNonNull(matrix, "matrix must not be null"));
			return this;
		}

		public Builder projectionMatrix(Matrix4fc matrix) {
			this.projectionMatrix = new Matrix4f(Objects.requireNonNull(matrix, "matrix must not be null"));
			return this;
		}

		public Builder inverseModelViewMatrix(Matrix4fc matrix) {
			this.inverseModelViewMatrix = matrix != null ? new Matrix4f(matrix) : null;
			return this;
		}

		public Builder inverseProjectionMatrix(Matrix4fc matrix) {
			this.inverseProjectionMatrix = matrix != null ? new Matrix4f(matrix) : null;
			return this;
		}

		public Builder cameraPosition(double x, double y, double z) {
			this.cameraX = x;
			this.cameraY = y;
			this.cameraZ = z;
			return this;
		}

		public Builder worldTimeTicks(long worldTimeTicks) {
			this.worldTimeTicks = worldTimeTicks;
			return this;
		}

		public Builder frameTimeCounterSeconds(float frameTimeCounterSeconds) {
			this.frameTimeCounterSeconds = frameTimeCounterSeconds;
			return this;
		}

		public Builder tickDelta(float tickDelta) {
			this.tickDelta = tickDelta;
			return this;
		}

		public Builder frameIndex(int frameIndex) {
			this.frameIndex = frameIndex;
			return this;
		}

		public Builder viewport(int width, int height) {
			this.viewportWidth = Math.max(0, width);
			this.viewportHeight = Math.max(0, height);
			return this;
		}

		public Builder shadowPassActive(boolean shadowPassActive) {
			this.shadowPassActive = shadowPassActive;
			return this;
		}

		public Builder underwater(boolean underwater) {
			this.underwater = underwater;
			return this;
		}

		public Builder rainStrength(float rainStrength) {
			this.rainStrength = rainStrength;
			return this;
		}

		public Builder dimensionId(String dimensionId) {
			this.dimensionId = Objects.requireNonNull(dimensionId, "dimensionId must not be null");
			return this;
		}

		public Builder renderRegionCount(int renderRegionCount) {
			this.renderRegionCount = Math.max(0, renderRegionCount);
			return this;
		}

		public Builder multiDrawIndirect(boolean multiDrawIndirect) {
			this.multiDrawIndirect = multiDrawIndirect;
			return this;
		}

		public VulkanFrameContext build() {
			return new VulkanFrameContext(this);
		}
	}
}
