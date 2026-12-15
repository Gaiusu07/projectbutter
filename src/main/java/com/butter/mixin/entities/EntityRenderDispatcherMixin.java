package com.butter.mixin.entities;

import com.butter.core.ButterClientMod;
import com.butter.opt.entities.DistantEntityThrottler;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Applies distant culling and secondary shadow/animation throttling to ground items
 * and passive mobs in {@link EntityRenderDispatcher}.
 */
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
			if (DistantEntityThrottler.getInstance().shouldCullEntity(entity, camX, camY, camZ)) {
				cir.setReturnValue(false);
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Entity culling fallback triggered.", t);
		}
	}

	@Inject(method = "extractEntity", at = @At("RETURN"))
	private <E extends Entity> void butter$throttleDistantEntityVisuals(
		E entity,
		float partialTick,
		CallbackInfoReturnable<EntityRenderState> cir
	) {
		try {
			DistantEntityThrottler.getInstance().applyDistantRenderThrottle(entity, cir.getReturnValue());
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Entity render throttle fallback triggered.", t);
		}
	}
}
