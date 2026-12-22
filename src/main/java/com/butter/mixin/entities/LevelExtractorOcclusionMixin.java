package com.butter.mixin.entities;

import com.butter.opt.entities.EntityOcclusionCuller;
import com.butter.opt.entities.WallCuller;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Adds occlusion to vanilla's entity visibility test (which only checks frustum and whether the
 * section is compiled): entities hidden behind terrain or walls are not extracted for rendering.
 */
@Mixin(LevelExtractor.class)
public class LevelExtractorOcclusionMixin {
	@Shadow
	private ClientLevel level;

	@Inject(
		method = "extract",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;extractVisibleEntities(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V")
	)
	private void butter$beginWallCulling(DeltaTracker deltaTracker, Camera camera, float partialTick, CallbackInfo ci) {
		WallCuller.getInstance().beginFrame(level, camera.position());
	}

	@Inject(method = "extract", at = @At("RETURN"))
	private void butter$endWallCulling(DeltaTracker deltaTracker, Camera camera, float partialTick, CallbackInfo ci) {
		WallCuller.getInstance().endFrame();
	}

	@Inject(method = "isEntityVisible", at = @At("RETURN"), cancellable = true)
	private void butter$cullOccludedEntity(
		Entity entity,
		Frustum frustum,
		double camX,
		double camY,
		double camZ,
		float partialTick,
		long fadeInMillis,
		CallbackInfoReturnable<Boolean> cir
	) {
		if (cir.getReturnValueZ() && EntityOcclusionCuller.getInstance().shouldSkipRender(entity, partialTick)) {
			cir.setReturnValue(false);
		}
	}
}
