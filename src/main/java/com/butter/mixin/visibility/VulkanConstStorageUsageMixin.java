package com.butter.mixin.visibility;

import com.butter.opt.visibility.gpu.GpuOcclusionCuller;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import org.lwjgl.vulkan.VK10;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Lets Butter's own buffers be written by its compute shaders; the game's API has no such usage. */
@Mixin(VulkanConst.class)
public class VulkanConstStorageUsageMixin {
	@ModifyReturnValue(method = "bufferUsageToVk", at = @At("RETURN"))
	private static int butter$storageBuffer(int vkUsage, int usage) {
		return (usage & GpuOcclusionCuller.USAGE_STORAGE) != 0 ? vkUsage | VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT : vkUsage;
	}
}
