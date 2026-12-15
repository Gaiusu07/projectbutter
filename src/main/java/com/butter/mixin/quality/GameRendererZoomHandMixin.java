package com.butter.mixin.quality;

import com.butter.opt.quality.SmoothZoomController;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hides the first-person hand while Butter's zoom is in, like the spyglass does: the hand keeps its own
 * fixed FOV, so it would otherwise stay on screen, unzoomed, over the zoomed view.
 */
@Mixin(GameRenderer.class)
public class GameRendererZoomHandMixin {
	@Inject(method = "renderItemInHand", at = @At("HEAD"), cancellable = true, require = 0)
	private void butter$hideHandWhileZoomed(CallbackInfo ci) {
		if (SmoothZoomController.getInstance().isZoomedIn()) {
			ci.cancel();
		}
	}
}
