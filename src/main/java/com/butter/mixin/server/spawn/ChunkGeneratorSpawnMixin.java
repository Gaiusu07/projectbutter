package com.butter.mixin.server.spawn;

import com.butter.opt.server.SpawnTweaks;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.attribute.EnvironmentAttribute;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.level.chunk.ChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The biome's spawn list is read once per block and spawn pass ({@link SpawnTweaks}). */
@Mixin(ChunkGenerator.class)
public abstract class ChunkGeneratorSpawnMixin {
	@WrapOperation(method = "getMobsAt", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/attribute/EnvironmentAttributeSystem;getValue(Lnet/minecraft/world/attribute/EnvironmentAttribute;Lnet/minecraft/core/BlockPos;)Ljava/lang/Object;"))
	private Object butter$spawnSettings(EnvironmentAttributeSystem attributes, EnvironmentAttribute<?> attribute, BlockPos pos,
		Operation<Object> original) {
		return SpawnTweaks.settingsAt(attributes, attribute, pos, original);
	}
}
