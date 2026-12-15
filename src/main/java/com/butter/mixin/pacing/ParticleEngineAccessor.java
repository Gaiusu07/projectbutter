package com.butter.mixin.pacing;

import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.particles.ParticleLimit;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Exposes {@link ParticleEngine#updateCount(ParticleLimit, int)} so
 * {@link com.butter.opt.pacing.ParticleBudgetController} can compact dead particles cleanly.
 */
@Mixin(ParticleEngine.class)
public interface ParticleEngineAccessor {
	@Invoker("updateCount")
	void butter$updateCount(ParticleLimit limit, int delta);
}
