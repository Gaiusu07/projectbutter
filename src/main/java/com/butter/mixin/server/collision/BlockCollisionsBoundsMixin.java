package com.butter.mixin.server.collision;

import com.butter.opt.server.BlockCollisionTweaks;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.BlockCollisions;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Before placing a non-cube shape and intersecting it with the searched box, the sweep checks the
 * shape's outer box. A shape that cannot overlap comes back empty, which vanilla then drops, as it
 * would have dropped the empty intersection ({@link BlockCollisionTweaks#cannotTouch}).
 */
@Mixin(BlockCollisions.class)
public abstract class BlockCollisionsBoundsMixin {
	@Shadow
	@Final
	private AABB box;

	@WrapOperation(method = "computeNext",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/shapes/VoxelShape;move(Lnet/minecraft/core/Vec3i;)Lnet/minecraft/world/phys/shapes/VoxelShape;", ordinal = 1))
	private VoxelShape butter$skipOutOfReach(VoxelShape shape, Vec3i pos, Operation<VoxelShape> original) {
		if (BlockCollisionTweaks.isEnabled() && BlockCollisionTweaks.cannotTouch(shape, pos.getX(), pos.getY(), pos.getZ(), this.box)) {
			return Shapes.empty();
		}
		return original.call(shape, pos);
	}
}
