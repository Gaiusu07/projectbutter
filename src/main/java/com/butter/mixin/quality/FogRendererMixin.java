package com.butter.mixin.quality;

import com.butter.opt.quality.VisualQualityController;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Applies terrain and underwater fog distance multipliers from {@link VisualQualityController}.
 */
@Mixin(value = FogRenderer.class, priority = 1150)
public class FogRendererMixin {
	@Inject(method = "setupFog", at = @At("RETURN"))
	private void butter$onSetupFog(
		Camera camera,
		int renderDistance,
		DeltaTracker deltaTracker,
		float darkenWorldAmount,
		ClientLevel level,
		CallbackInfoReturnable<FogData> cir
	) {
		try {
			VisualQualityController.getInstance().applyFogMultipliers(camera, cir.getReturnValue());
		} catch (Throwable t) {
			VisualQualityController.getInstance().tripFallback("FogRenderer.setupFog", t);
		}
	}
}
