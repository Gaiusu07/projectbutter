package com.butter.mixin.render;

import com.butter.opt.render.vulkan.VulkanStateSkip;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.backend.api.BackendRenderPipeline;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import it.unimi.dsi.fastutil.objects.ReferenceList;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Objects;

/**
 * Drops pipeline, uniform and buffer binds that repeat what this render pass already has bound
 * ({@link VulkanStateSkip}). A new render pass object starts with nothing remembered, so its first
 * bind of each kind always reaches Vulkan.
 */
@Mixin(VulkanRenderPass.class)
public class VulkanRenderPassStateSkipMixin {
	@Shadow
	protected VulkanRenderPipeline pipeline;

	@Shadow
	@Final
	protected ReferenceList<Object> uniforms;

	@Unique
	private int butter$vertexSlot = -1;
	@Unique
	private long butter$vertexBuffer;
	@Unique
	private long butter$vertexOffset;
	@Unique
	private long butter$indexBuffer;
	@Unique
	private IndexType butter$indexType;

	@Inject(method = "setPipeline", at = @At("HEAD"), cancellable = true)
	private void butter$samePipeline(BackendRenderPipeline next, CallbackInfo ci) {
		if (!VulkanStateSkip.isEnabled()) {
			return;
		}
		boolean same = next != null && next == this.pipeline;
		VulkanStateSkip.pipeline(same);
		if (same) {
			ci.cancel();
		}
	}

	@Inject(method = "setUniform", at = @At("HEAD"), cancellable = true)
	private void butter$sameUniform(int index, Object value, CallbackInfo ci) {
		if (!VulkanStateSkip.isEnabled()) {
			return;
		}
		boolean same = value != null && index >= 0 && index < this.uniforms.size()
			&& Objects.equals(this.uniforms.get(index), value);
		VulkanStateSkip.uniform(same);
		if (same) {
			ci.cancel();
		}
	}

	@Inject(method = "setVertexBuffer", at = @At("HEAD"), cancellable = true)
	private void butter$sameVertexBuffer(int slot, GpuBufferSlice slice, CallbackInfo ci) {
		if (slice == null || !VulkanStateSkip.isEnabled() || !(slice.buffer() instanceof VulkanGpuBuffer buffer)) {
			return;
		}
		long vk = buffer.vkBuffer();
		long offset = slice.offset();
		boolean same = slot == this.butter$vertexSlot && vk == this.butter$vertexBuffer && offset == this.butter$vertexOffset;
		VulkanStateSkip.buffer(same);
		if (same) {
			ci.cancel();
			return;
		}
		// Only slot 0 is remembered; a bind to any other slot forgets it to stay safe.
		this.butter$vertexSlot = slot == 0 ? 0 : -1;
		this.butter$vertexBuffer = vk;
		this.butter$vertexOffset = offset;
	}

	@Inject(method = "setIndexBuffer", at = @At("HEAD"), cancellable = true)
	private void butter$sameIndexBuffer(GpuBuffer gpuBuffer, IndexType type, CallbackInfo ci) {
		if (!VulkanStateSkip.isEnabled() || !(gpuBuffer instanceof VulkanGpuBuffer buffer)) {
			return;
		}
		long vk = buffer.vkBuffer();
		boolean same = vk == this.butter$indexBuffer && type == this.butter$indexType && vk != 0L;
		VulkanStateSkip.buffer(same);
		if (same) {
			ci.cancel();
			return;
		}
		this.butter$indexBuffer = vk;
		this.butter$indexType = type;
	}
}
