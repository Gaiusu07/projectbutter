package com.butter.mixin.visibility;

import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.opt.entities.BlockEntityCuller;
import com.butter.opt.visibility.ViewDrivenVisibilityEngine;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.ChunkLoadingRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * Hands the frame's camera to Butter's visibility rules and trims the list of visible sections the game collected.
 */
@Mixin(value = SectionOcclusionGraph.class, priority = 1100)
public class SectionOcclusionGraphVisibilityMixin {
	@Inject(method = "update", at = @At("HEAD"))
	private void butter$onOcclusionUpdateHead(
		CameraRenderState cameraRenderState,
		int viewDistance,
		ChunkLoadingRenderState chunkLoadingRenderState,
		CallbackInfo ci
	) {
		if (!ButterConfigManager.get().general.modEnabled) {
			return;
		}
		try {
			ViewDrivenVisibilityEngine.getInstance().onCameraUpdate(cameraRenderState);
			BlockEntityCuller.getInstance().updateFrustum(cameraRenderState.cullFrustum);
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Camera visibility update fallback triggered.", t);
		}
	}

	@Inject(method = "addSectionsInFrustum", at = @At("RETURN"))
	private void butter$onAddSectionsInFrustumReturn(
		Frustum frustum,
		List<SectionRenderDispatcher.RenderSection> visibleSections,
		List<SectionRenderDispatcher.RenderSection> nearbyVisibleSections,
		CallbackInfo ci
	) {
		if (!ButterConfigManager.get().general.modEnabled) {
			return;
		}
		com.butter.metrics.ButterMetrics metrics = com.butter.metrics.ButterMetrics.getInstance();
		long start = metrics.phaseStart();
		try {
			BlockEntityCuller.getInstance().updateFrustum(frustum);
			ViewDrivenVisibilityEngine.getInstance().filterVisibleSections(visibleSections, nearbyVisibleSections);
			com.butter.opt.chunk.lod.SectionLod.getInstance().afterVisibleSections();
		} finally {
			com.butter.opt.visibility.BlockEntitySections.onVisibleSectionsChanged();
			metrics.phaseEnd(com.butter.metrics.FramePhase.EXTRACT_BUTTER_FILTER, start);
		}
	}
}
