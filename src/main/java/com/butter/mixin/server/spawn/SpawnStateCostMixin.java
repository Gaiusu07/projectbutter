package com.butter.mixin.server.spawn;

import com.butter.opt.server.SpawnTweaks;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.attribute.EnvironmentAttribute;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The spawn cost check reuses the spawn settings read for the same block ({@link SpawnTweaks}). */
@Mixin(targets = "net.minecraft.world.level.NaturalSpawner$SpawnState")
public abstract class SpawnStateCostMixin {
	@WrapOperation(method = "canSpawn", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/attribute/EnvironmentAttributeSystem;getValue(Lnet/minecraft/world/attribute/EnvironmentAttribute;Lnet/minecraft/core/BlockPos;)Ljava/lang/Object;"))
	private Object butter$spawnSettings(EnvironmentAttributeSystem attributes, EnvironmentAttribute<?> attribute, BlockPos pos,
		Operation<Object> original) {
		return SpawnTweaks.settingsAt(attributes, attribute, pos, original);
	}
}
