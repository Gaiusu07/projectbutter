package com.butter.mixin.server.collision;

import com.butter.opt.server.BlockCollisionTweaks;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalBooleanRef;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;

/**
 * An entity resting on a block skips the entity search and the block sweep of {@code collide}
 * ({@link BlockCollisionTweaks#isResting}); the answer is the one vanilla would give.
 */
@Mixin(Entity.class)
public abstract class EntityRestingCollisionMixin {
	@WrapOperation(method = "collide(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getEntityCollisions(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Ljava/util/List;"))
	private List<VoxelShape> butter$checkResting(Level level, Entity entity, AABB area, Operation<List<VoxelShape>> original,
		@Local(argsOnly = true) Vec3 movement, @Share("butterResting") LocalBooleanRef resting) {
		if (BlockCollisionTweaks.isResting(level, (Entity) (Object) this, movement)) {
			resting.set(true);
			return List.of();
		}
		return original.call(level, entity, area);
	}

	@WrapOperation(method = "collide(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;collideBoundingBox(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Lnet/minecraft/world/level/Level;Ljava/util/List;)Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 butter$restingResult(Entity entity, Vec3 movement, AABB box, Level level, List<VoxelShape> shapes,
		Operation<Vec3> original, @Share("butterResting") LocalBooleanRef resting) {
		if (resting.get()) {
			return BlockCollisionTweaks.restingResult();
		}
		return original.call(entity, movement, box, level, shapes);
	}
}
