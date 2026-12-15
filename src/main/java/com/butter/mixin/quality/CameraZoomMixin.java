package com.butter.mixin.quality;

import com.butter.core.ButterClientMod;
import com.butter.opt.quality.SmoothZoomController;
import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Applies Butter's optional smooth FOV zoom multiplier when active.
 */
@Mixin(value = Camera.class, priority = 1150)
public class CameraZoomMixin {
	@Inject(method = "calculateFov", at = @At("RETURN"), cancellable = true)
	private void butter$onCalculateFov(float partialTick, CallbackInfoReturnable<Float> cir) {
		try {
			float multiplier = SmoothZoomController.getInstance().updateAndGetFovMultiplier();
			if (multiplier < 0.999f) {
				cir.setReturnValue(Math.max(1.0f, cir.getReturnValueF() * multiplier));
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Camera zoom FOV hook error.", t);
		}
	}
}
