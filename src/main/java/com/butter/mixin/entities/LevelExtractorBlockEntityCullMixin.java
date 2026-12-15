package com.butter.mixin.entities;

import com.butter.core.ButterClientMod;
import com.butter.opt.entities.BlockEntityCuller;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Wraps the whole block entity extraction step of {@code LevelExtractor.extract}, whoever
 * implements it. Before it runs, the culler gets this frame's culling frustum; after it, render
 * states the culler would have rejected are dropped, which covers mods that replace vanilla's
 * extraction loop and so bypass {@code tryExtractRenderState} (Twilight Forest's carminite-lib).
 * High priority so this wrapper is the outer one and always runs.
 */
@Mixin(value = LevelExtractor.class, priority = 1500)
public class LevelExtractorBlockEntityCullMixin {
	@WrapOperation(
		method = "extract",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;extractVisibleBlockEntities(Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/state/level/LevelRenderState;)V"
		),
		require = 0
	)
	private void butter$cullExtractedBlockEntities(
		LevelExtractor self,
		Camera camera,
		float partialTick,
		LevelRenderState state,
		Operation<Void> original,
		@Local(name = "cullFrustum") Frustum cullFrustum
	) {
		BlockEntityCuller culler = BlockEntityCuller.getInstance();
		int before = 0;
		try {
			culler.beginExtraction(cullFrustum);
			before = state.blockEntityRenderStates.size();
		} catch (Throwable t) {
			ButterClientMod.LOGGER.debug("[Butter] Block entity cull setup skipped.", t);
		}
		original.call(self, camera, partialTick, state);
		try {
			Minecraft mc = Minecraft.getInstance();
			culler.filterExtracted(state.blockEntityRenderStates, before,
				mc.levelRenderer != null ? mc.levelRenderer.blockEntityRenderDispatcher() : null,
				camera != null ? camera.position() : null);
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Block entity post-extraction culling failed.", t);
		}
	}
}
