package com.butter.mixin.entities;

import com.butter.metrics.EntityExtractProfiler;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;

/** Times each client entity tick (with its passengers) by type, during {@code /butter bench} or with diagnostics on. */
@Mixin(value = ClientLevel.class, priority = 400)
public class ClientLevelTickProfileMixin {
	@WrapMethod(method = "tickNonPassenger", require = 0)
	private void butter$profileTick(Entity entity, Operation<Void> original) {
		if (!com.butter.metrics.ButterMetrics.getInstance().isSubsystemTimingActive()) {
			original.call(entity);
			return;
		}
		com.butter.metrics.FocusStackSampler sampler = com.butter.metrics.FocusStackSampler.getInstance();
		int prevFocus = entity == net.minecraft.client.Minecraft.getInstance().player
			? sampler.enter(com.butter.metrics.FocusStackSampler.PLAYER_TICK) : -1;
		long t0 = System.nanoTime();
		try {
			original.call(entity);
		} finally {
			if (prevFocus >= 0) {
				sampler.exit(prevFocus);
			}
			long dt = System.nanoTime() - t0;
			EntityExtractProfiler.TICKS.record(
				entity.getType(), false, dt, entity
			);
		}
	}
}
