package com.butter.mixin.particles;

import net.minecraft.client.particle.Particle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Particle.class)
public interface ParticlePositionAccessor {
	@Accessor("x")
	double butter$x();

	@Accessor("y")
	double butter$y();

	@Accessor("z")
	double butter$z();

	@Accessor("xo")
	double butter$xo();

	@Accessor("yo")
	double butter$yo();

	@Accessor("zo")
	double butter$zo();
}
