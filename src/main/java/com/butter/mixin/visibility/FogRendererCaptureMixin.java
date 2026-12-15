package com.butter.mixin.visibility;

import com.butter.opt.visibility.FogSectionCulling;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Hands this frame's fog to {@link FogSectionCulling}. */
@Mixin(FogRenderer.class)
public class FogRendererCaptureMixin {
	@Shadow
	private static boolean fogEnabled;

	@Inject(method = "setupFog", at = @At("RETURN"))
	private void butter$captureFog(Camera camera, int renderDistance, DeltaTracker deltaTracker, float darkness, ClientLevel level,
		CallbackInfoReturnable<FogData> cir) {
		FogData data = cir.getReturnValue();
		if (data != null) {
			FogSectionCulling.onFog(data, fogEnabled);
		}
	}
}
