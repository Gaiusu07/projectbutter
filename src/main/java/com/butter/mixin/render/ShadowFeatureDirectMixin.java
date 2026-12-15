package com.butter.mixin.render;

import com.butter.opt.render.shadow.EntityShadows;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.feature.ShadowFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Shadow quads written straight into the buffer ({@link EntityShadows#prepare}). */
@Mixin(ShadowFeatureRenderer.class)
public class ShadowFeatureDirectMixin {
	@Inject(method = "prepare", at = @At("HEAD"), cancellable = true)
	private void butter$prepareDirect(ShadowFeatureRenderer.Submit submit, VertexConsumer consumer, CallbackInfo ci) {
		if (EntityShadows.prepare(submit, consumer)) {
			ci.cancel();
		}
	}
}
