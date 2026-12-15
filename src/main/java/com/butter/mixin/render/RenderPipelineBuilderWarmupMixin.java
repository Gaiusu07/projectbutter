package com.butter.mixin.render;

import com.butter.opt.render.pipeline.PipelineWarmup;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Hands every built pipeline to {@link PipelineWarmup}. */
@Mixin(RenderPipeline.Builder.class)
public class RenderPipelineBuilderWarmupMixin {
	@Inject(method = "build", at = @At("RETURN"))
	private void butter$onBuilt(CallbackInfoReturnable<RenderPipeline> cir) {
		PipelineWarmup.onBuilt(cir.getReturnValue());
	}
}
