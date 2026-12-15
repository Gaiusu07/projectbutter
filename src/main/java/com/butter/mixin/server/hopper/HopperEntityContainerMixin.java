package com.butter.mixin.server.hopper;

import com.butter.opt.server.ContainerEntityIndex;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;
import java.util.function.Predicate;

/** Hoppers look for container entities among the containers of each section only ({@link ContainerEntityIndex}). */
@Mixin(HopperBlockEntity.class)
public abstract class HopperEntityContainerMixin {
	@WrapOperation(method = "getEntityContainer",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;"))
	private static List<Entity> butter$containersOnly(Level level, Entity except, AABB box, Predicate<? super Entity> predicate,
		Operation<List<Entity>> original) {
		List<Entity> fast = ContainerEntityIndex.find(level, except, box, predicate);
		return fast != null ? fast : original.call(level, except, box, predicate);
	}
}
