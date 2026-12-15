package com.butter.mixin.quality;

import com.butter.opt.quality.SmartTextureAnimationController;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Scopes {@link SmartTextureAnimationController} strictly to the block texture atlas so
 * entity, GUI, and mod-specific atlases remain completely untouched.
 */
@Mixin(value = TextureAtlas.class, priority = 1150)
public class TextureAtlasAnimationMixin {
	@Shadow
	@Final
	private Identifier location;

	@Inject(method = "cycleAnimationFrames", at = @At("HEAD"))
	private void butter$onCycleHead(CallbackInfo ci) {
		try {
			SmartTextureAnimationController.getInstance().beginAtlasCycle(this.location);
		} catch (Throwable t) {
			SmartTextureAnimationController.getInstance().tripFallback("TextureAtlas.cycleAnimationFrames#HEAD", t);
		}
	}

	@Inject(method = "cycleAnimationFrames", at = @At("RETURN"))
	private void butter$onCycleReturn(CallbackInfo ci) {
		try {
			SmartTextureAnimationController.getInstance().endAtlasCycle();
		} catch (Throwable t) {
			SmartTextureAnimationController.getInstance().tripFallback("TextureAtlas.cycleAnimationFrames#RETURN", t);
		}
	}
}
