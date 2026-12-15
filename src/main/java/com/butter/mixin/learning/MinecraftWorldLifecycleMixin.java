package com.butter.mixin.learning;

import com.butter.core.ButterClientMod;
import com.butter.learning.WorldPatternLearner;
import com.butter.opt.chunk.BelowFeetSelectiveMesher;
import com.butter.opt.chunk.CompactTerrainVertexWriter;
import com.butter.opt.chunk.ConnectedFaceOcclusionCuller;
import com.butter.opt.chunk.buffer.RegionBufferPool;
import com.butter.opt.chunk.buffer.SharedQuadIndexBuffer;
import com.butter.opt.chunk.mesh.ButterTerrainMesher;
import com.butter.opt.chunk.region.TerrainRenderRegionManager;
import com.butter.opt.chunk.VulkanChunkUploadCoalescer;
import com.butter.opt.entities.BlockEntityCuller;
import com.butter.opt.modpack.ModelStateInterner;
import com.butter.opt.modpack.SectionRebuildDebouncer;
import com.butter.opt.quality.SmartTextureAnimationController;
import com.butter.opt.quality.SmoothZoomController;
import com.butter.opt.translucency.AsyncTranslucencySorter;
import com.butter.opt.visibility.ViewDrivenVisibilityEngine;
import com.butter.opt.visibility.VisibilityContextTracker;
import net.minecraft.client.GameLoadCookie;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.CompletableFuture;

/**
 * Hooks {@link Minecraft} world load, unload, resource reload (F3+T), and shutdown events
 * to flush persisted learning weights and clean up per-world/resource caches cleanly.
 */
@Mixin(value = Minecraft.class, priority = 1100)
public class MinecraftWorldLifecycleMixin {
	@Inject(method = "setLevel", at = @At("TAIL"))
	private void butter$onSetLevel(ClientLevel level, CallbackInfo ci) {
		try {
			if (level != null) {
				com.butter.metrics.WorldLeakWatch.check();
			}
			SectionRebuildDebouncer.getInstance().clear();
			BlockEntityCuller.getInstance().clearFrustum();
			ViewDrivenVisibilityEngine.getInstance().reset();
			VulkanChunkUploadCoalescer.getInstance().reset();
			TerrainRenderRegionManager.getInstance().reset();
			RegionBufferPool.getInstance().reset();
			ButterTerrainMesher.getInstance().reset();
			SharedQuadIndexBuffer.getInstance().close();
			AsyncTranslucencySorter.getInstance().reset();
			com.butter.opt.visibility.SectionOcclusionOracle.getInstance().reset();
			SmartTextureAnimationController.getInstance().reset();
			SmoothZoomController.getInstance().reset();
			VisibilityContextTracker.endShadowView();
			WorldPatternLearner.getInstance().onWorldOrDimensionLoaded((Minecraft) (Object) this, level);
			if (level != null) {
				com.butter.metrics.ButterMetrics.getInstance().armStallWatch();
				com.butter.metrics.WorldAllocationReport.worldJoined();
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] World load lifecycle hook error.", t);
		}
	}

	// 26.3 leaves a world through disconnect(Screen, boolean, boolean), which does not call clearClientLevel.
	@Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;ZZ)V", at = @At("HEAD"), require = 0)
	private void butter$onDisconnect(Screen screen, boolean keepResourcePacks, boolean stopSound, CallbackInfo ci) {
		try {
			com.butter.metrics.WorldAllocationReport.worldLeft();
			if (!com.butter.config.ButterConfigManager.get().general.diagnostics) {
				com.butter.opt.gui.TooltipCache.clear();
				return;
			}
			com.butter.metrics.EntityExtractProfiler.TICKS.logTopAndReset(12);
			com.butter.metrics.EntityExtractProfiler.getInstance().logTopAndReset(8);
			com.butter.opt.sound.SoundPlayGuard.logAndReset();
			com.butter.opt.gui.TooltipCache.clear();
			com.butter.metrics.WorldLeakWatch.check();
			com.butter.metrics.WorldLeakWatch.leaving(((Minecraft) (Object) this).level);
			if (com.butter.opt.gui.TooltipCache.hits() + com.butter.opt.gui.TooltipCache.misses() > 0L) {
				ButterClientMod.LOGGER.info("[Butter] Item tooltips reused: {} of {}", com.butter.opt.gui.TooltipCache.hits(),
					com.butter.opt.gui.TooltipCache.hits() + com.butter.opt.gui.TooltipCache.misses());
			}
			if (com.butter.opt.gui.TextSplitCache.hits() + com.butter.opt.gui.TextSplitCache.misses() > 0L) {
				ButterClientMod.LOGGER.info("[Butter] Wrapped text reused: {} of {} wraps", com.butter.opt.gui.TextSplitCache.hits(),
					com.butter.opt.gui.TextSplitCache.hits() + com.butter.opt.gui.TextSplitCache.misses());
			}
			long beSkipped = com.butter.opt.entities.ClientBlockEntityTickSkip.takeSkippedAndReset();
			if (beSkipped > 0L) {
				ButterClientMod.LOGGER.info("[Butter] Client block entity ticks skipped off-screen this world: {}", beSkipped);
			}
			com.butter.opt.chunk.region.TerrainRenderRegionManager terrain = com.butter.opt.chunk.region.TerrainRenderRegionManager.getInstance();
			long regionHits = terrain.takeRegionCacheHits();
			long regionMisses = terrain.takeRegionCacheMisses();
			if (regionHits + regionMisses > 0L) {
				ButterClientMod.LOGGER.info("[Butter] Terrain region commands reused when rebuilding: {} of {} region-layers ({}%)",
					regionHits, regionHits + regionMisses, regionHits * 100L / (regionHits + regionMisses));
			}
			String serverLight = com.butter.metrics.ServerLightStats.takeSummary();
			if (serverLight != null) {
				ButterClientMod.LOGGER.info(serverLight);
			}
			String light = com.butter.opt.pacing.ClientLightBudget.takeSummary();
			if (light != null) {
				ButterClientMod.LOGGER.info(light);
			}
			String tagIndex = com.butter.opt.server.TagSelectorIndex.takeSummary();
			if (tagIndex != null) {
				ButterClientMod.LOGGER.info(tagIndex);
			}
			com.butter.metrics.FocusStackSampler.getInstance().logAndReset();
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Entity cost summary failed.", t);
		}
	}

	@Inject(method = "clearClientLevel", at = @At("HEAD"))
	private void butter$onClearClientLevel(Screen screen, CallbackInfo ci) {
		try {
			if (com.butter.config.ButterConfigManager.get().general.diagnostics) {
				com.butter.metrics.EntityExtractProfiler.TICKS.logTopAndReset(12);
				com.butter.metrics.EntityExtractProfiler.getInstance().logTopAndReset(8);
			}
			WorldPatternLearner.getInstance().onWorldUnloading();
			SectionRebuildDebouncer.getInstance().clear();
			BlockEntityCuller.getInstance().clearFrustum();
			ViewDrivenVisibilityEngine.getInstance().reset();
			VulkanChunkUploadCoalescer.getInstance().reset();
			TerrainRenderRegionManager.getInstance().reset();
			RegionBufferPool.getInstance().reset();
			ButterTerrainMesher.getInstance().reset();
			SharedQuadIndexBuffer.getInstance().close();
			AsyncTranslucencySorter.getInstance().reset();
			com.butter.opt.visibility.SectionOcclusionOracle.getInstance().reset();
			SmartTextureAnimationController.getInstance().reset();
			SmoothZoomController.getInstance().reset();
			VisibilityContextTracker.endShadowView();
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] World unload lifecycle hook error.", t);
		}
	}

	@Inject(
		method = "reloadResourcePacks(ZLnet/minecraft/client/GameLoadCookie;)Ljava/util/concurrent/CompletableFuture;",
		at = @At("HEAD")
	)
	private void butter$onReloadResourcePacks(
		boolean error,
		GameLoadCookie cookie,
		CallbackInfoReturnable<CompletableFuture<Void>> cir
	) {
		try {
			ModelStateInterner.getInstance().clearModelPools();
			BlockEntityCuller.getInstance().clearFrustum();
			VulkanChunkUploadCoalescer.getInstance().reset();
			TerrainRenderRegionManager.getInstance().reset();
			RegionBufferPool.getInstance().reset();
			SharedQuadIndexBuffer.getInstance().close();
			AsyncTranslucencySorter.getInstance().reset();
			com.butter.opt.visibility.SectionOcclusionOracle.getInstance().reset();
			SmartTextureAnimationController.getInstance().clearSpriteBindings();
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Resource reload cleanup hook error.", t);
		}
	}

	@Inject(method = "close", at = @At("HEAD"))
	private void butter$onMinecraftClose(CallbackInfo ci) {
		try {
			WorldPatternLearner.getInstance().onClientStopping();
			SectionRebuildDebouncer.getInstance().clear();
			BlockEntityCuller.getInstance().clearFrustum();
			ViewDrivenVisibilityEngine.getInstance().reset();
			VulkanChunkUploadCoalescer.getInstance().reset();
			TerrainRenderRegionManager.getInstance().reset();
			RegionBufferPool.getInstance().reset();
			ButterTerrainMesher.getInstance().reset();
			SharedQuadIndexBuffer.getInstance().close();
			AsyncTranslucencySorter.getInstance().reset();
			com.butter.opt.visibility.SectionOcclusionOracle.getInstance().reset();
			SmartTextureAnimationController.getInstance().reset();
			SmoothZoomController.getInstance().reset();
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Client shutdown cleanup hook error.", t);
		}
	}
}
