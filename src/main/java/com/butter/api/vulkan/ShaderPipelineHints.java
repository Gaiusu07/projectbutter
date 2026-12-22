package com.butter.api.vulkan;

import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * Pipeline hints declared by an active shader backend so Butter can automatically
 * enable shadow support or disable incompatible client optimizations.
 */
public final class ShaderPipelineHints {
	public static final ShaderPipelineHints DEFAULT = builder().build();

	/**
	 * Client-side optimizations that a shader pack may mark as incompatible.
	 */
	public enum OptimizationFlag {
		VIEW_DRIVEN_TRAVERSAL,
		/** Has no effect since 1.0.1: the feature is gone. */
		@Deprecated
		DYNAMIC_FRUSTUM_HYSTERESIS,
		/** Has no effect since 1.0.1: the feature is gone. */
		@Deprecated
		OPENING_PORTAL_EXPANSION,
		DEFER_DISTANT_CHUNK_MESHING,
		BLOCK_ENTITY_DISTANCE_CULLING,
		ENTITY_CULLING,
		SKIP_INVISIBLE_ENTITY_UPDATES,
		ADAPTIVE_FRAME_PACING,
		COMPACT_TERRAIN_VERTEX_FORMAT,
		REGION_MULTI_DRAW_BATCHING,
		ASYNC_TRANSLUCENCY_SORT,
		BELOW_FEET_MESH_CUT,
		OCCLUDED_CONNECTED_FACE_CULLING
	}

	private final boolean requiresShadowPass;
	private final float maxShadowDistanceBlocks;
	private final int shadowMapResolution;
	private final Set<OptimizationFlag> disabledOptimizations;

	private ShaderPipelineHints(Builder builder) {
		this.requiresShadowPass = builder.requiresShadowPass;
		this.maxShadowDistanceBlocks = Math.max(0.0f, builder.maxShadowDistanceBlocks);
		this.shadowMapResolution = Math.max(0, builder.shadowMapResolution);
		this.disabledOptimizations = builder.disabledOptimizations.isEmpty()
			? Collections.emptySet()
			: Collections.unmodifiableSet(EnumSet.copyOf(builder.disabledOptimizations));
	}

	public static Builder builder() {
		return new Builder();
	}

	public boolean requiresShadowPass() {
		return requiresShadowPass;
	}

	public float maxShadowDistanceBlocks() {
		return maxShadowDistanceBlocks;
	}

	public int shadowMapResolution() {
		return shadowMapResolution;
	}

	public Set<OptimizationFlag> disabledOptimizations() {
		return disabledOptimizations;
	}

	public boolean isOptimizationDisabled(OptimizationFlag flag) {
		return flag != null && disabledOptimizations.contains(flag);
	}

	public static final class Builder {
		private boolean requiresShadowPass = false;
		private float maxShadowDistanceBlocks = 0.0f;
		private int shadowMapResolution = 0;
		private final EnumSet<OptimizationFlag> disabledOptimizations = EnumSet.noneOf(OptimizationFlag.class);

		private Builder() {
		}

		public Builder requiresShadowPass(boolean requiresShadowPass) {
			this.requiresShadowPass = requiresShadowPass;
			return this;
		}

		public Builder maxShadowDistanceBlocks(float maxShadowDistanceBlocks) {
			this.maxShadowDistanceBlocks = maxShadowDistanceBlocks;
			return this;
		}

		public Builder shadowMapResolution(int shadowMapResolution) {
			this.shadowMapResolution = shadowMapResolution;
			return this;
		}

		public Builder disableOptimization(OptimizationFlag flag) {
			this.disabledOptimizations.add(Objects.requireNonNull(flag, "flag must not be null"));
			return this;
		}

		public Builder disableOptimizations(Collection<OptimizationFlag> flags) {
			Objects.requireNonNull(flags, "flags must not be null");
			for (OptimizationFlag flag : flags) {
				disableOptimization(flag);
			}
			return this;
		}

		public ShaderPipelineHints build() {
			return new ShaderPipelineHints(this);
		}
	}
}
