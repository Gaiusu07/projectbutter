package com.butter.mixin.render;

import com.butter.opt.render.pipeline.PipelineWarmup;
import com.mojang.blaze3d.systems.RenderSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Tells {@link PipelineWarmup} that a reload installed a new pipeline cache. */
@Mixin(RenderSystem.class)
public class RenderSystemPipelineCacheSwapMixin {
	@Inject(method = "setCurrentPipelineCache", at = @At("RETURN"))
	private static void butter$onCacheChanged(CallbackInfoReturnable<?> cir) {
		PipelineWarmup.onCacheChanged();
	}
}
