package com.butter.mixin.chunk;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.VulkanFrameContext;
import com.butter.opt.chunk.region.TerrainRenderRegionManager;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Routes {@link ChunkSectionsToRender#renderLayers} (reached from both {@code renderGroup} and
 * {@code renderOit}) to Butter's region renderer when this instance is the sentinel Butter
 * returned for the frame. Vanilla instances keep their own draw, wrapped in
 * {@link ButterVulkanApi} terrain phase callbacks when listeners are registered.
 */
@Mixin(value = ChunkSectionsToRender.class, priority = 1150)
public class ChunkSectionsToRenderMixin {
	@Shadow
	@Final
	private GpuBufferSlice terrainTransformUBO;

	@Unique
	private VulkanFrameContext butter$phaseContext = null;

	@Inject(method = "renderLayers", at = @At("HEAD"), cancellable = true)
	private void butter$onRenderLayersHead(
		ChunkSectionLayer[] layers,
		GpuSampler sampler,
		RenderPass renderPass,
		GpuTextureView blockAtlas,
		GpuTextureView lightmap,
		RenderPipeline singlePipelineOverride,
		RenderPipeline multiDrawPipelineOverride,
		CallbackInfo ci
	) {
		butter$phaseContext = null;
		TerrainRenderRegionManager manager = TerrainRenderRegionManager.getInstance();
		if (manager.isActiveSentinel(this)) {
			// Butter's renderLayers fires its own phase callbacks. If it fails, the sentinel holds
			// no draws, so letting vanilla continue just draws nothing for this one frame.
			if (manager.renderLayers(
				layers,
				terrainTransformUBO,
				sampler,
				renderPass,
				blockAtlas,
				lightmap,
				singlePipelineOverride,
				multiDrawPipelineOverride
			)) {
				ci.cancel();
			}
			return;
		}

		ButterVulkanApi api = ButterVulkanApi.getInstance();
		if (layers == null || !api.hasActivePhaseListeners()) {
			return;
		}
		VulkanFrameContext ctx = manager.buildFrameContext();
		butter$phaseContext = ctx;
		for (ChunkSectionLayer layer : layers) {
			if (layer != null) {
				api.dispatchBeforePhase(TerrainRenderRegionManager.toRenderPhase(layer), ctx);
			}
		}
	}

	@Inject(method = "renderLayers", at = @At("RETURN"))
	private void butter$onRenderLayersReturn(
		ChunkSectionLayer[] layers,
		GpuSampler sampler,
		RenderPass renderPass,
		GpuTextureView blockAtlas,
		GpuTextureView lightmap,
		RenderPipeline singlePipelineOverride,
		RenderPipeline multiDrawPipelineOverride,
		CallbackInfo ci
	) {
		VulkanFrameContext ctx = butter$phaseContext;
		butter$phaseContext = null;
		if (ctx == null || layers == null) {
			return;
		}
		ButterVulkanApi api = ButterVulkanApi.getInstance();
		for (ChunkSectionLayer layer : layers) {
			if (layer != null) {
				api.dispatchAfterPhase(TerrainRenderRegionManager.toRenderPhase(layer), ctx);
			}
		}
	}
}
