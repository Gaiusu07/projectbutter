package com.butter.mixin.particles;

import com.butter.opt.entities.WallCuller;
import com.butter.opt.particles.ParticleKinds;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.QuadParticleGroup;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Particles behind walls are not drawn. */
@Mixin(QuadParticleGroup.class)
public class QuadParticleGroupMixin {
	@WrapWithCondition(method = "extractRenderState", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/particle/SingleQuadParticle;extract(Lnet/minecraft/client/renderer/state/level/QuadParticleRenderState;Lnet/minecraft/client/Camera;F)V"))
	private boolean butter$skipBehindWalls(SingleQuadParticle particle, QuadParticleRenderState state, Camera camera, float partialTick) {
		if (!WallCuller.getInstance().looksAtParticles() || !ParticleKinds.drawsAtItsPlace(particle.getClass())) {
			return true;
		}
		ParticlePositionAccessor at = (ParticlePositionAccessor) (Particle) particle;
		return !WallCuller.getInstance().isParticleHidden(at.butter$x(), at.butter$y(), at.butter$z(),
			at.butter$xo(), at.butter$yo(), at.butter$zo(), particle.getQuadSize(partialTick));
	}
}
