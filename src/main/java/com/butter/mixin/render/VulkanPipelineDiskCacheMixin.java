package com.butter.mixin.render;

import com.butter.opt.render.pipeline.VulkanPipelineDiskCache;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.nio.LongBuffer;

/** Hands the disk-backed pipeline cache to every Vulkan pipeline creation ({@link VulkanPipelineDiskCache}). */
@Mixin(VulkanRenderPipeline.class)
public class VulkanPipelineDiskCacheMixin {
	@WrapOperation(method = "compile", at = @At(value = "INVOKE", target = "Lorg/lwjgl/vulkan/VK12;vkCreateGraphicsPipelines(Lorg/lwjgl/vulkan/VkDevice;JLorg/lwjgl/vulkan/VkGraphicsPipelineCreateInfo$Buffer;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Ljava/nio/LongBuffer;)I"))
	private static int butter$withCache(VkDevice device, long pipelineCache, VkGraphicsPipelineCreateInfo.Buffer infos,
		VkAllocationCallbacks allocator, LongBuffer out, Operation<Integer> original) {
		return original.call(device, VulkanPipelineDiskCache.cacheFor(device, pipelineCache), infos, allocator, out);
	}
}
