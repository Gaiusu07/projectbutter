package com.butter.mixin.entities;

import com.butter.opt.entities.EntityOcclusionCuller;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Adds occlusion to vanilla's entity visibility test (which only checks frustum and whether the
 * section is compiled): entities hidden behind terrain are not extracted for rendering.
 */
@Mixin(LevelExtractor.class)
public class LevelExtractorOcclusionMixin {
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
		if (cir.getReturnValueZ() && EntityOcclusionCuller.getInstance().shouldSkipRender(entity)) {
			cir.setReturnValue(false);
		}
	}
}
