package com.butter.mixin.quality;

import com.butter.opt.quality.VisualQualityController;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Thins rain and snow precipitation columns deterministically according to Butter quality settings.
 */
@Mixin(value = WeatherEffectRenderer.class, priority = 1150)
public class WeatherEffectRendererMixin {
	@Inject(method = "extractRenderState", at = @At("TAIL"))
	private void butter$onExtractWeatherState(
		ClientLevel level,
		float partialTick,
		Vec3 cameraPos,
		WeatherRenderState state,
		CallbackInfo ci
	) {
		try {
			VisualQualityController.getInstance().filterWeatherRenderState(state);
		} catch (Throwable t) {
			VisualQualityController.getInstance().tripFallback("WeatherEffectRenderer.extractRenderState", t);
		}
	}
}
