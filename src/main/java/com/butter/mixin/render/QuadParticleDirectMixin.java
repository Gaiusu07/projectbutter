package com.butter.mixin.render;

import com.butter.opt.render.direct.QuadFastPaths;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Particle quads written whole, without the per-particle quaternion and per-vertex vectors. */
@Mixin(QuadParticleRenderState.class)
public class QuadParticleDirectMixin {
	@Inject(method = "renderRotatedQuad", at = @At("HEAD"), cancellable = true)
	private void butter$renderDirect(VertexConsumer consumer, float x, float y, float z, float qx, float qy, float qz, float qw,
		float size, float u0, float u1, float v0, float v1, int color, int light, CallbackInfo ci) {
		if (QuadFastPaths.particleQuad(consumer, x, y, z, qx, qy, qz, qw, size, u0, u1, v0, v1, color, light)) {
			ci.cancel();
		}
	}
}
