package com.butter.mixin;

import com.butter.metrics.ButterMetrics;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.ChunkLoadingRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Measures visibility traversal duration in {@link SectionOcclusionGraph#update}.
 */
@Mixin(value = SectionOcclusionGraph.class, priority = 500)
public class SectionOcclusionGraphMetricsMixin {
	@Unique
	private long butter$visibilityStartNanos;
	@Unique
	private boolean butter$measureVisibility;

	@Inject(method = "update", at = @At("HEAD"))
	private void butter$onUpdateHead(
		CameraRenderState cameraRenderState,
		int viewDistance,
		ChunkLoadingRenderState chunkLoadingRenderState,
		CallbackInfo ci
	) {
		boolean active = ButterMetrics.getInstance().isSubsystemTimingActive();
		butter$measureVisibility = active;
		if (active) {
			butter$visibilityStartNanos = System.nanoTime();
		}
	}

	@Inject(method = "update", at = @At("RETURN"))
	private void butter$onUpdateReturn(
		CameraRenderState cameraRenderState,
		int viewDistance,
		ChunkLoadingRenderState chunkLoadingRenderState,
		CallbackInfo ci
	) {
		if (butter$measureVisibility) {
			butter$measureVisibility = false;
			ButterMetrics.getInstance().recordVisibilityTime(System.nanoTime() - butter$visibilityStartNanos);
		}
	}
}
