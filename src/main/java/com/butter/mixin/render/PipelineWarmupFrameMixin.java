package com.butter.mixin.render;

import com.butter.opt.render.pipeline.PipelineWarmup;
import com.butter.opt.render.pipeline.VulkanPipelineDiskCache;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Per-frame hook for {@link PipelineWarmup} and {@link VulkanPipelineDiskCache}. */
@Mixin(Minecraft.class)
public class PipelineWarmupFrameMixin {
	@Inject(method = "renderFrame", at = @At("HEAD"))
	private void butter$warmupFrame(boolean advanceGameTime, CallbackInfo ci) {
		PipelineWarmup.onFrame();
		VulkanPipelineDiskCache.onFrame();
	}
}
