package com.butter.mixin.server.explosion;

import com.butter.opt.server.ExplosionExposure;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Exposure lines that ask only the collision shape, once per block per entity ({@link ExplosionExposure}). */
@Mixin(ServerExplosion.class)
public abstract class ServerExplosionExposureMixin {
	@Inject(method = "getSeenPercent", at = @At("HEAD"))
	private static void butter$newEntity(Vec3 center, Entity entity, CallbackInfoReturnable<Float> cir) {
		ExplosionExposure.beginEntity();
	}

	@WrapOperation(method = "getSeenPercent", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/Level;clip(Lnet/minecraft/world/level/ClipContext;)Lnet/minecraft/world/phys/BlockHitResult;"))
	private static BlockHitResult butter$collisionOnlyClip(Level level, ClipContext context, Operation<BlockHitResult> original) {
		ClipContextAccessor access = (ClipContextAccessor) context;
		if (!ExplosionExposure.isEnabled() || access.butter$block() != ClipContext.Block.COLLIDER || access.butter$fluid() != ClipContext.Fluid.NONE) {
			return original.call(level, context);
		}
		ExplosionExposure.Cache cache = ExplosionExposure.cache();
		Vec3 from = context.getFrom();
		Vec3 to = context.getTo();
		return BlockGetter.traverseBlocks(from, to, context, (ctx, pos) -> {
			long key = pos.asLong();
			VoxelShape shape = cache.get(key);
			if (shape == null) {
				shape = ctx.getBlockShape(level.getBlockState(pos), level, pos);
				cache.put(key, shape);
			}
			// Vanilla's clipWithInteractionOverride is non-null exactly when this is; the fluid shape is empty.
			return shape.clip(from, to, pos);
		}, ctx -> {
			Vec3 delta = ctx.getFrom().subtract(ctx.getTo());
			return BlockHitResult.miss(ctx.getTo(), Direction.getApproximateNearest(delta.x, delta.y, delta.z), BlockPos.containing(ctx.getTo()));
		});
	}
}
