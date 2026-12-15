package com.butter.mixin;

import com.butter.metrics.ButterMetrics;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Measures chunk compilation and block entity submission durations in {@link LevelRenderer}.
 */
@Mixin(value = LevelRenderer.class, priority = 500)
public class LevelRendererMetricsMixin {
	@Unique
	private long butter$chunkStartNanos;

	@Unique
	private long butter$blockEntityStartNanos;

	@Unique
	private boolean butter$measureChunk;

	@Unique
	private boolean butter$measureBlockEntities;

	@Inject(method = "compileSections", at = @At("HEAD"))
	private void butter$onCompileSectionsHead(CameraRenderState cameraRenderState, CallbackInfo ci) {
		boolean active = ButterMetrics.getInstance().isSubsystemTimingActive();
		butter$measureChunk = active;
		if (active) {
			butter$chunkStartNanos = System.nanoTime();
		}
	}

	@Inject(method = "compileSections", at = @At("RETURN"))
	private void butter$onCompileSectionsReturn(CameraRenderState cameraRenderState, CallbackInfo ci) {
		if (butter$measureChunk) {
			butter$measureChunk = false;
			ButterMetrics.getInstance().recordChunkTime(System.nanoTime() - butter$chunkStartNanos);
		}
	}

	@Inject(method = "submitBlockEntities", at = @At("HEAD"))
	private void butter$onSubmitBlockEntitiesHead(
		PoseStack poseStack,
		LevelRenderState levelRenderState,
		SubmitNodeCollector submitNodeCollector,
		CallbackInfo ci
	) {
		boolean active = ButterMetrics.getInstance().isSubsystemTimingActive();
		butter$measureBlockEntities = active;
		if (active) {
			butter$blockEntityStartNanos = System.nanoTime();
		}
	}

	@Inject(method = "submitBlockEntities", at = @At("RETURN"))
	private void butter$onSubmitBlockEntitiesReturn(
		PoseStack poseStack,
		LevelRenderState levelRenderState,
		SubmitNodeCollector submitNodeCollector,
		CallbackInfo ci
	) {
		if (butter$measureBlockEntities) {
			butter$measureBlockEntities = false;
			ButterMetrics.getInstance().recordBlockEntityTime(System.nanoTime() - butter$blockEntityStartNanos);
		}
	}
}
