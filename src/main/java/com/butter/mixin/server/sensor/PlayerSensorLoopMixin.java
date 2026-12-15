package com.butter.mixin.server.sensor;

import com.butter.opt.server.SensorTweaks;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.PlayerSensor;
import net.minecraft.world.entity.ai.sensing.Sensor;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** {@code PlayerSensor.doTick} with loops: same filters, same stable sort, same memories ({@link SensorTweaks}). */
@Mixin(PlayerSensor.class)
public abstract class PlayerSensorLoopMixin extends Sensor<LivingEntity> {
	@Shadow
	protected abstract double getFollowDistance(LivingEntity entity);

	@Inject(method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V", at = @At("HEAD"), cancellable = true)
	private void butter$doTick(ServerLevel level, LivingEntity entity, CallbackInfo ci) {
		if (!SensorTweaks.isEnabled()) {
			return;
		}
		SensorTweaks.playerScan();
		List<ServerPlayer> players = level.players();
		ArrayList<Player> nearest = new ArrayList<>();
		for (int i = 0; i < players.size(); i++) {
			ServerPlayer player = players.get(i);
			if (EntitySelector.NO_SPECTATORS.test(player) && entity.closerThan(player, this.getFollowDistance(entity))) {
				nearest.add(player);
			}
		}
		nearest.sort(Comparator.comparingDouble(entity::distanceToSqr));
		Brain<?> brain = entity.getBrain();
		brain.setMemory(MemoryModuleType.NEAREST_PLAYERS, nearest);
		ArrayList<Player> visible = new ArrayList<>();
		for (int i = 0; i < nearest.size(); i++) {
			Player player = nearest.get(i);
			if (isEntityTargetable(level, entity, player)) {
				visible.add(player);
			}
		}
		brain.setMemory(MemoryModuleType.NEAREST_VISIBLE_PLAYER, visible.isEmpty() ? null : visible.get(0));
		ArrayList<Player> attackable = new ArrayList<>();
		for (int i = 0; i < visible.size(); i++) {
			Player player = visible.get(i);
			if (isEntityAttackable(level, entity, player)) {
				attackable.add(player);
			}
		}
		List<Player> attackableView = Collections.unmodifiableList(attackable);
		brain.setMemory(MemoryModuleType.NEAREST_VISIBLE_ATTACKABLE_PLAYERS, attackableView);
		brain.setMemory(MemoryModuleType.NEAREST_VISIBLE_ATTACKABLE_PLAYER, attackableView.isEmpty() ? null : attackableView.get(0));
		ci.cancel();
	}
}
