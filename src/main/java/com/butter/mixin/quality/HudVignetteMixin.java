package com.butter.mixin.quality;

import com.butter.opt.quality.VisualQualityController;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Allows disabling the screen corner vignette overlay while keeping HUD clarity intact.
 */
@Mixin(value = Hud.class, priority = 1150)
public class HudVignetteMixin {
	@Inject(method = "extractVignette", at = @At("HEAD"), cancellable = true)
	private void butter$onExtractVignette(GuiGraphicsExtractor graphics, Entity cameraEntity, CallbackInfo ci) {
		try {
			if (!VisualQualityController.getInstance().shouldRenderVignette()) {
				ci.cancel();
			}
		} catch (Throwable t) {
			VisualQualityController.getInstance().tripFallback("Hud.extractVignette", t);
		}
	}
}
