package com.butter.mixin.server.sensor;

import com.butter.opt.server.SensorTweaks;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.TemptingSensor;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * {@code TemptingSensor.doTick} with one loop: the player vanilla's stable sort would put first is the
 * first one with the smallest distance, so a running minimum with a strict comparison finds the same one.
 */
@Mixin(TemptingSensor.class)
public abstract class TemptingSensorLoopMixin {
	@Shadow
	@Final
	private static TargetingConditions TEMPT_TARGETING;

	@Shadow
	private boolean playerHoldingTemptation(PathfinderMob mob, Player player) {
		throw new AssertionError();
	}

	@Inject(method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/PathfinderMob;)V", at = @At("HEAD"), cancellable = true)
	private void butter$doTick(ServerLevel level, PathfinderMob mob, CallbackInfo ci) {
		if (!SensorTweaks.isEnabled()) {
			return;
		}
		SensorTweaks.playerScan();
		Brain<?> brain = mob.getBrain();
		TargetingConditions conditions = TEMPT_TARGETING.copy().range(mob.getAttributeValue(Attributes.TEMPT_RANGE));
		List<ServerPlayer> players = level.players();
		Player best = null;
		double bestDistance = 0.0;
		for (int i = 0; i < players.size(); i++) {
			ServerPlayer player = players.get(i);
			if (EntitySelector.NO_SPECTATORS.test(player) && conditions.test(level, mob, player)
				&& this.playerHoldingTemptation(mob, player) && !mob.hasPassenger(player)) {
				double distance = mob.distanceToSqr(player);
				if (best == null || Double.compare(distance, bestDistance) < 0) {
					best = player;
					bestDistance = distance;
				}
			}
		}
		if (best != null) {
			brain.setMemory(MemoryModuleType.TEMPTING_PLAYER, best);
		} else {
			brain.eraseMemory(MemoryModuleType.TEMPTING_PLAYER);
		}
		ci.cancel();
	}
}
