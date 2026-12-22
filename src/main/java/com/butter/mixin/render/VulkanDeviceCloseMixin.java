package com.butter.mixin.render;

import com.butter.opt.render.pipeline.VulkanPipelineDiskCache;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Saves and destroys the disk-backed pipeline cache before the device goes away. */
@Mixin(VulkanDevice.class)
public class VulkanDeviceCloseMixin {
	@Inject(method = "close", at = @At("HEAD"))
	private void butter$saveCache(CallbackInfo ci) {
		com.butter.opt.visibility.gpu.GpuOcclusionCuller.getInstance().onDeviceClose();
		VulkanPipelineDiskCache.onDeviceClose(((VulkanDevice) (Object) this).vkDevice());
	}
}
