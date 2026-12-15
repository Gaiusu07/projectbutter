package com.butter.mixin.server.spawn;

import com.butter.opt.server.SpawnTweaks;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.attribute.EnvironmentAttribute;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.LocalMobCapCalculator;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Spawn answers are worked out once per block and pass ({@link SpawnTweaks}). */
@Mixin(NaturalSpawner.class)
public abstract class NaturalSpawnerMemoMixin {
	private static final String PASS = "spawnCategoryForPosition(Lnet/minecraft/world/entity/MobCategory;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/NaturalSpawner$SpawnPredicate;Lnet/minecraft/world/level/NaturalSpawner$AfterSpawnCallback;)V";

	@Inject(method = PASS, at = @At("HEAD"))
	private static void butter$beginPass(MobCategory category, ServerLevel level, ChunkAccess chunk, BlockPos start,
		NaturalSpawner.SpawnPredicate predicate, NaturalSpawner.AfterSpawnCallback callback, CallbackInfo ci) {
		SpawnTweaks.state().beginPass(level, category, level.environmentAttributes());
	}

	@Inject(method = PASS, at = @At("RETURN"))
	private static void butter$endPass(MobCategory category, ServerLevel level, ChunkAccess chunk, BlockPos start,
		NaturalSpawner.SpawnPredicate predicate, NaturalSpawner.AfterSpawnCallback callback, CallbackInfo ci) {
		SpawnTweaks.state().endPass();
	}

	@WrapOperation(method = PASS, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/level/ServerLevel;addFreshEntityWithPassengers(Lnet/minecraft/world/entity/Entity;)V"))
	private static void butter$mobAdded(ServerLevel level, Entity entity, Operation<Void> original) {
		SpawnTweaks.state().mobAdded();
		original.call(level, entity);
		SpawnTweaks.state().mobAdded();
	}

	@WrapOperation(method = {"getRandomSpawnMobAt", "canSpawnMobAt"}, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/NaturalSpawner;mobsAt(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/world/entity/MobCategory;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/util/random/WeightedList;"))
	@SuppressWarnings("unchecked")
	private static WeightedList<MobSpawnSettings.SpawnerData> butter$recallList(ServerLevel level, StructureManager structures,
		ChunkGenerator generator, MobCategory category, BlockPos pos, Operation<WeightedList<MobSpawnSettings.SpawnerData>> original) {
		SpawnTweaks state = SpawnTweaks.state();
		long key = pos.asLong();
		Object known = state.recallList(level, category, key);
		if (known != null) {
			return (WeightedList<MobSpawnSettings.SpawnerData>) known;
		}
		WeightedList<MobSpawnSettings.SpawnerData> list = original.call(level, structures, generator, category, pos);
		state.rememberList(level, category, key, list);
		return list;
	}

	@Inject(method = "createState", at = @At("HEAD"))
	private static void butter$beginCensus(int chunks, ServerLevel level, NaturalSpawner.ChunkGetter getter,
		LocalMobCapCalculator caps, CallbackInfoReturnable<NaturalSpawner.SpawnState> cir) {
		SpawnTweaks.state().beginCensus(level.environmentAttributes());
	}

	@Inject(method = "createState", at = @At("RETURN"))
	private static void butter$endCensus(int chunks, ServerLevel level, NaturalSpawner.ChunkGetter getter,
		LocalMobCapCalculator caps, CallbackInfoReturnable<NaturalSpawner.SpawnState> cir) {
		SpawnTweaks.state().endCensus();
	}

	@WrapOperation(method = "lambda$createState$0", require = 0, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/attribute/EnvironmentAttributeSystem;getValue(Lnet/minecraft/world/attribute/EnvironmentAttribute;Lnet/minecraft/core/BlockPos;)Ljava/lang/Object;"))
	private static Object butter$censusSettings(EnvironmentAttributeSystem attributes, EnvironmentAttribute<?> attribute,
		BlockPos pos, Operation<Object> original) {
		return SpawnTweaks.settingsAt(attributes, attribute, pos, original);
	}

}
