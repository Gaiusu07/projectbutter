package com.butter.mixin.pacing;

import com.butter.core.ButterClientMod;
import com.butter.opt.pacing.ParticleBudgetController;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleGroup;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Queue;

/**
 * Replaces {@link ParticleGroup#tickParticles()} iterator removal with O(1) swap-remove
 * compaction and section-visibility + frame-budget throttling via {@link ParticleBudgetController}.
 */
@Mixin(value = ParticleGroup.class, priority = 1100)
public class ParticleGroupPacingMixin<P extends Particle> {
	@Shadow
	@Final
	protected ParticleEngine engine;

	@Shadow
	@Final
	protected Queue<P> particles;

	@Inject(method = "tickParticles", at = @At("HEAD"), cancellable = true)
	private void butter$onTickParticles(CallbackInfo ci) {
		try {
			ParticleEngineAccessor accessor = (this.engine instanceof ParticleEngineAccessor a) ? a : null;
			if (ParticleBudgetController.getInstance().tickGroupWithSwapRemove(accessor, this.particles)) {
				ci.cancel();
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] ParticleGroup tick fallback triggered.", t);
		}
	}
}
