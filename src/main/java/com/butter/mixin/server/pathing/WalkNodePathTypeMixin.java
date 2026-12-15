package com.butter.mixin.server.pathing;

import com.butter.opt.server.PathTweaks;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Path type from the state's cache, and the neighbor check skipped for hazard-free sections ({@link PathTweaks}). */
@Mixin(WalkNodeEvaluator.class)
public abstract class WalkNodePathTypeMixin {
	@Inject(method = "getPathTypeFromState(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/pathfinder/PathType;",
		at = @At("HEAD"), cancellable = true)
	private static void butter$cachedType(BlockGetter getter, BlockPos pos, CallbackInfoReturnable<PathType> cir) {
		if (PathTweaks.isOneBlock(getter) || !PathTweaks.isEnabled()) {
			return;
		}
		PathType type = PathTweaks.cachedType(getter.getBlockState(pos));
		if (type != null) {
			cir.setReturnValue(type);
		}
	}

	@Inject(method = "checkNeighbourBlocks", at = @At("HEAD"), cancellable = true)
	private static void butter$safeNeighbors(PathfindingContext context, int x, int y, int z, PathType type, CallbackInfoReturnable<PathType> cir) {
		if (PathTweaks.isEnabled() && PathTweaks.neighborsSurelySafe(context.level(), x, y, z)) {
			cir.setReturnValue(type);
		}
	}
}
