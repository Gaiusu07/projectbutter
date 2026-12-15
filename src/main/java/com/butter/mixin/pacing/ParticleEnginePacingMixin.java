package com.butter.mixin.pacing;

import com.butter.core.ButterClientMod;
import com.butter.opt.pacing.FramePacingBudget;
import com.butter.opt.pacing.ParticleBudgetController;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.particles.ParticleOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Defers cosmetic or off-screen particle creation when the current frame has exceeded
 * {@link FramePacingBudget} or the target section is occluded.
 */
@Mixin(value = ParticleEngine.class, priority = 1100)
public class ParticleEnginePacingMixin {
	@Inject(method = "createParticle", at = @At("HEAD"), cancellable = true)
	private void butter$deferCosmeticParticlesOverBudget(
		ParticleOptions options,
		double x,
		double y,
		double z,
		double xd,
		double yd,
		double zd,
		CallbackInfoReturnable<Particle> cir
	) {
		try {
			ParticleBudgetController controller = ParticleBudgetController.getInstance();
			if (controller.shouldSkipCreateParticle(x, y, z)) {
				cir.setReturnValue(null);
			} else {
				controller.onRecordSpawn();
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Particle pacing fallback triggered.", t);
		}
	}
}
