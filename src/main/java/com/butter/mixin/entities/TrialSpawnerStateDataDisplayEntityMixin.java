package com.butter.mixin.entities;

import com.butter.opt.entities.display.DisplayEntityRetry;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityProcessor;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerStateData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** Remembers a failed display entity instead of retrying it every frame ({@link DisplayEntityRetry}). */
@Mixin(TrialSpawnerStateData.class)
public class TrialSpawnerStateDataDisplayEntityMixin {
	@Unique
	private final DisplayEntityRetry butter$displayRetry = new DisplayEntityRetry();

	@WrapOperation(method = "getOrCreateDisplayEntity", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/EntityType;loadEntityRecursive(Lnet/minecraft/nbt/CompoundTag;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/EntitySpawnRequest;Lnet/minecraft/world/entity/EntityProcessor;)Lnet/minecraft/world/entity/Entity;"))
	private Entity butter$loadOnce(CompoundTag tag, Level level, EntitySpawnRequest request, EntityProcessor processor, Operation<Entity> original) {
		return this.butter$displayRetry.load(tag, () -> original.call(tag, level, request, processor));
	}
}
