package com.butter.mixin.quality;

import com.butter.core.ButterClientMod;
import com.butter.opt.quality.SmoothZoomController;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Proportionally reduces mouse sensitivity while Butter smooth zoom is engaged.
 */
@Mixin(value = MouseHandler.class, priority = 1150)
public class MouseHandlerZoomMixin {
	@Shadow
	private double accumulatedDX;

	@Shadow
	private double accumulatedDY;

	@Inject(method = "turnPlayer", at = @At("HEAD"))
	private void butter$onTurnPlayer(double partialTick, CallbackInfo ci) {
		try {
			double scale = SmoothZoomController.getInstance().getMouseSensitivityScale();
			if (scale < 0.999) {
				accumulatedDX *= scale;
				accumulatedDY *= scale;
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Mouse zoom sensitivity hook error.", t);
		}
	}
}
