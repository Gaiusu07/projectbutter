package com.butter.mixin.visibility;

import com.butter.opt.visibility.occlusion.GpuLimitMonitor;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Times how long each submit waits for a GPU that has fallen behind ({@link GpuLimitMonitor}). */
@Mixin(VulkanCommandEncoder.class)
public class VulkanCommandEncoderGpuWaitMixin {
	@WrapOperation(
		method = "submit",
		require = 0,
		at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/backend/vulkan/VulkanCommandEncoder;awaitSubmitCompletion(JJ)Z")
	)
	private boolean butter$timeGpuWait(VulkanCommandEncoder encoder, long submitIndex, long timeoutNanos, Operation<Boolean> original) {
		long from = System.nanoTime();
		boolean completed = original.call(encoder, submitIndex, timeoutNanos);
		GpuLimitMonitor.getInstance().onSubmit(System.nanoTime() - from);
		return completed;
	}
}
