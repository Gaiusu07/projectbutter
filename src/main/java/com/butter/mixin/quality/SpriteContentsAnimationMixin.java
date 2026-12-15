package com.butter.mixin.quality;

import com.butter.opt.quality.SmartTextureAnimationController;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Associates created {@link SpriteContents.AnimationState} instances with their sprite
 * identifier for frustum/distance-aware texture animation throttling.
 */
@Mixin(value = SpriteContents.class, priority = 1150)
public class SpriteContentsAnimationMixin {
	@Inject(method = "createAnimationState", at = @At("RETURN"))
	private void butter$onCreateAnimationState(
		GpuBufferSlice bufferSlice,
		int size,
		CallbackInfoReturnable<SpriteContents.AnimationState> cir
	) {
		try {
			SpriteContents.AnimationState state = cir.getReturnValue();
			if (state != null) {
				SmartTextureAnimationController.getInstance().registerAnimationState(
					state,
					((SpriteContents) (Object) this).name()
				);
			}
		} catch (Throwable t) {
			SmartTextureAnimationController.getInstance().tripFallback("SpriteContents.createAnimationState", t);
		}
	}
}
