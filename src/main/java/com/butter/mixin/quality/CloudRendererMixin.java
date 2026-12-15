package com.butter.mixin.quality;

import com.butter.opt.quality.VisualQualityController;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.renderer.CloudRenderer;
import net.minecraft.client.renderer.oit.OitRenderPassProvider;
import net.minecraft.client.renderer.oit.OitStage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Allows toggling sky cloud rendering independently of vanilla video presets.
 */
@Mixin(value = CloudRenderer.class, priority = 1150)
public class CloudRendererMixin {
	@Inject(
		method = "render(Lnet/minecraft/client/CloudStatus;Lcom/mojang/renderpearl/api/commands/RenderPass;)V",
		at = @At("HEAD"),
		cancellable = true
	)
	private void butter$onRenderClouds(CloudStatus status, RenderPass renderPass, CallbackInfo ci) {
		try {
			if (!VisualQualityController.getInstance().shouldRenderClouds()) {
				ci.cancel();
			}
		} catch (Throwable t) {
			VisualQualityController.getInstance().tripFallback("CloudRenderer.render", t);
		}
	}

	@Inject(method = "renderOit", at = @At("HEAD"), cancellable = true)
	private void butter$onRenderCloudsOit(
		CloudStatus status,
		OitStage stage,
		GpuTextureView view,
		OitRenderPassProvider.Parameters params,
		CallbackInfo ci
	) {
		try {
			if (!VisualQualityController.getInstance().shouldRenderClouds()) {
				ci.cancel();
			}
		} catch (Throwable t) {
			VisualQualityController.getInstance().tripFallback("CloudRenderer.renderOit", t);
		}
	}
}
