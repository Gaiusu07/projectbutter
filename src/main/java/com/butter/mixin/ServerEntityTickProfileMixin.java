package com.butter.mixin;

import com.butter.metrics.FocusStackSampler;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Times each integrated-server entity tick (with its passengers) by type while the server tick is
 * being sampled, for the "entity ticks by type" line of the world-exit report.
 */
@Mixin(value = ServerLevel.class, priority = 400)
public class ServerEntityTickProfileMixin {
	@WrapMethod(method = "tickNonPassenger", require = 0)
	private void butter$profileServerEntity(Entity entity, Operation<Void> original) {
		FocusStackSampler sampler = FocusStackSampler.getInstance();
		if (!sampler.timingServerEntities()) {
			original.call(entity);
			return;
		}
		long t0 = System.nanoTime();
		try {
			original.call(entity);
		} finally {
			sampler.serverEntityTick(entity.getType(), System.nanoTime() - t0);
		}
	}
}
