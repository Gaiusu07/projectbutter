package com.butter.mixin.quality;

import com.butter.opt.quality.SmartTextureAnimationController;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Throttles or pauses unseen/distant animated block sprites during atlas animation ticks.
 */
@Mixin(value = SpriteContents.AnimationState.class, priority = 1150)
public class AnimationStateTickMixin {
	@Inject(method = "tick", at = @At("HEAD"), cancellable = true)
	private void butter$onTick(CallbackInfo ci) {
		try {
			if (!SmartTextureAnimationController.getInstance()
				.shouldTickAnimation((SpriteContents.AnimationState) (Object) this)) {
				ci.cancel();
			}
		} catch (Throwable t) {
			SmartTextureAnimationController.getInstance().tripFallback("AnimationState.tick", t);
		}
	}

	@Inject(method = "close", at = @At("HEAD"))
	private void butter$onClose(CallbackInfo ci) {
		try {
			SmartTextureAnimationController.getInstance()
				.unregisterAnimationState((SpriteContents.AnimationState) (Object) this);
		} catch (Throwable t) {
			SmartTextureAnimationController.getInstance().tripFallback("AnimationState.close", t);
		}
	}
}
