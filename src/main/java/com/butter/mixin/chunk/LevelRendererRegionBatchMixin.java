package com.butter.mixin.chunk;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.RenderPhase;
import com.butter.api.vulkan.VulkanFrameContext;
import com.butter.core.ButterClientMod;
import com.butter.opt.chunk.VulkanChunkUploadCoalescer;
import com.butter.opt.chunk.region.TerrainRenderRegionManager;
import com.butter.opt.quality.SmartTextureAnimationController;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.util.Util;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Takes over terrain draw preparation from {@link LevelRenderer#prepareChunkRendersIndirect}.
 *
 * <p>When Butter's region renderer is enabled and every visible section is present in its
 * arenas, Butter builds the per-frame section-info and indirect-command buffers itself and
 * returns an empty sentinel {@link ChunkSectionsToRender}; {@code ChunkSectionsToRenderMixin}
 * then draws Butter's regions in its place. Otherwise vanilla's own preparation runs unchanged.
 * The non-indirect {@link LevelRenderer#prepareChunkRenders} path (GPUs without indirect draw)
 * always stays vanilla.
 */
@Mixin(value = LevelRenderer.class, priority = 1150)
public class LevelRendererRegionBatchMixin {
	@Shadow
	@Final
	private ObjectArrayList<SectionRenderDispatcher.RenderSection> visibleSections;

	@Shadow
	@Final
	private OptionsRenderState optionsRenderState;

	@Shadow
	@Final
	private TextureManager textureManager;

	@Unique
	private void butter$observeVisibleSections() {
		butter$flushUploads();
		butter$markVisibleAnimatedSections();
	}

	@Unique
	private void butter$flushUploads() {
		try {
			// Apply staged chunk uploads before this frame's draw commands are built (see
			// VulkanChunkUploadCoalescer#flushBeforeFramePrepare for why it must happen here).
			VulkanChunkUploadCoalescer.getInstance().flushBeforeFramePrepare();
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Chunk upload flush fallback triggered.", t);
		}
	}

	/**
	 * Marks animated sprites of vanilla's visible sections. Only for frames vanilla draws: when
	 * Butter draws the terrain, prepareFrameRegions already marks each section it draws.
	 */
	@Unique
	private void butter$markVisibleAnimatedSections() {
		try {
			SmartTextureAnimationController.getInstance().markVisibleSections(visibleSections);
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Visible section observer fallback triggered.", t);
		}
	}

	/**
	 * Gives a shader backend that asked for shadows its slot: after the main terrain commands are
	 * built and before any terrain render pass opens, so it can prepare and draw its own passes
	 * with {@link ButterVulkanApi#prepareTerrainPass}.
	 */
	@Unique
	private static void butter$dispatchShadowPhase(TerrainRenderRegionManager manager) {
		ButterVulkanApi api = ButterVulkanApi.getInstance();
		if (!ButterVulkanApi.isShaderBackendActive()
			|| !api.getActivePipelineHints().requiresShadowPass()
			|| !api.hasActivePhaseListeners()) {
			return;
		}
		VulkanFrameContext ctx = manager.buildFrameContext();
		api.dispatchBeforePhase(RenderPhase.SHADOW_PASS, ctx);
		api.dispatchAfterPhase(RenderPhase.SHADOW_PASS, ctx);
	}

	@Inject(method = "prepareChunkRenders", at = @At("HEAD"))
	private void butter$onPrepareChunkRendersHead(
		Matrix4fc modelViewMatrix,
		boolean reverseTranslucent,
		CallbackInfoReturnable<ChunkSectionsToRender> cir
	) {
		TerrainRenderRegionManager manager = TerrainRenderRegionManager.getInstance();
		manager.clearActiveSentinel();
		// Non-indirect path: Butter can't draw here, so vanilla must own the geometry.
		manager.syncOwnership(false);
		butter$observeVisibleSections();
	}

	@Inject(method = "prepareChunkRendersIndirect", at = @At("HEAD"), cancellable = true)
	private void butter$onPrepareChunkRendersIndirectHead(
		Matrix4fc modelViewMatrix,
		boolean reverseTranslucent,
		CallbackInfoReturnable<ChunkSectionsToRender> cir
	) {
		TerrainRenderRegionManager manager = TerrainRenderRegionManager.getInstance();
		manager.clearActiveSentinel();
		manager.syncOwnership(true);
		butter$flushUploads();
		if (!manager.ownsTerrainUploads() || visibleSections == null) {
			butter$markVisibleAnimatedSections();
			return;
		}
		try {
			long fadeInMillis = Util.toMillis(optionsRenderState.chunkSectionFadeInTime);
			long prepStart = com.butter.metrics.ButterMetrics.getInstance().phaseStart();
			boolean prepared;
			try {
				prepared = manager.prepareFrameRegions(
					visibleSections,
					modelViewMatrix,
					reverseTranslucent,
					Util.getMillis(),
					fadeInMillis
				);
			} finally {
				com.butter.metrics.ButterMetrics.getInstance().phaseEnd(com.butter.metrics.FramePhase.RENDER_TERRAIN_PREPARE, prepStart);
			}
			if (!prepared) {
				butter$markVisibleAnimatedSections();
				return;
			}
			// Same terrain transform vanilla writes (model-view + block atlas size).
			GpuTextureView atlas = textureManager.getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView();
			GpuBufferSlice terrainTransform = RenderSystem.getDynamicUniforms()
				.writeTerrainTransform(modelViewMatrix, atlas.getWidth(0), atlas.getHeight(0));
			cir.setReturnValue(manager.createSentinelIndirectRender(terrainTransform));
			butter$dispatchShadowPhase(manager);
		} catch (Throwable t) {
			manager.clearActiveSentinel();
			manager.tripFallback("prepareChunkRendersIndirect", t);
			butter$markVisibleAnimatedSections();
		}
	}
}
