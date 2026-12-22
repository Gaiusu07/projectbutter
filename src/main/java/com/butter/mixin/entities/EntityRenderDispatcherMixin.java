package com.butter.mixin.entities;

import com.butter.core.ButterClientMod;
import com.butter.opt.entities.DistantEntityCuller;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Leaves far away dropped items and passive mobs out of the frame. */
@Mixin(value = EntityRenderDispatcher.class, priority = 1200)
public class EntityRenderDispatcherMixin {
	@Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
	private <E extends Entity> void butter$cullDistantPassiveEntity(
		E entity,
		Frustum frustum,
		double camX,
		double camY,
		double camZ,
		float partialTick,
		CallbackInfoReturnable<Boolean> cir
	) {
		try {
			if (DistantEntityCuller.getInstance().shouldCullEntity(entity, camX, camY, camZ)) {
				cir.setReturnValue(false);
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Entity culling fallback triggered.", t);
		}
	}
}
