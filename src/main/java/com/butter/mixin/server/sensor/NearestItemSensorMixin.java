package com.butter.mixin.server.sensor;

import com.butter.opt.server.SensorTweaks;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.ai.sensing.NearestItemSensor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Comparator;
import java.util.List;

/**
 * Drops the items the mob does not want (or that are too far) before the sort, instead of sorting all of
 * them and skipping those afterwards. Both checks only read state, and a stable sort of the survivors keeps
 * their order, so the stream after it finds the same item ({@link SensorTweaks}).
 */
@Mixin(NearestItemSensor.class)
public abstract class NearestItemSensorMixin {
	@WrapOperation(method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Mob;)V",
		at = @At(value = "INVOKE", target = "Ljava/util/List;sort(Ljava/util/Comparator;)V"))
	private void butter$filterBeforeSort(List<ItemEntity> items, Comparator<? super ItemEntity> comparator, Operation<Void> original,
		@Local(argsOnly = true) ServerLevel level, @Local(argsOnly = true) Mob mob) {
		if (SensorTweaks.isEnabled()) {
			int before = items.size();
			items.removeIf(item -> !(mob.wantsToPickUp(level, item.getItem()) && item.closerThan(mob, 32.0)));
			SensorTweaks.items(items.size(), before - items.size());
		}
		original.call(items, comparator);
	}
}
