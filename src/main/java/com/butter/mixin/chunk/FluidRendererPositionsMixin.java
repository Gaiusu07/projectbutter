package com.butter.mixin.chunk;

import com.butter.opt.chunk.mesh.PositionRing;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** Water and lava blocks read their neighbours through reused positions while sections are built ({@link PositionRing}). */
@Mixin(FluidRenderer.class)
public class FluidRendererPositionsMixin implements PositionRing.User {
	@Unique
	private PositionRing butter$positions;

	@Override
	public void butter$reusePositions() {
		butter$positions = new PositionRing();
	}

	@WrapOperation(
		method = "tesselate",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/core/BlockPos;relative(Lnet/minecraft/core/Direction;)Lnet/minecraft/core/BlockPos;"),
		require = 0
	)
	private BlockPos butter$relative(BlockPos pos, Direction direction, Operation<BlockPos> original) {
		PositionRing ring = butter$positions;
		return ring != null ? ring.relative(pos, direction) : original.call(pos, direction);
	}

	@WrapOperation(
		method = {
			"tesselate",
			"getHeight(Lnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/world/level/material/Fluid;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)F",
			"getLightCoords"
		},
		at = @At(value = "INVOKE", target = "Lnet/minecraft/core/BlockPos;above()Lnet/minecraft/core/BlockPos;"),
		require = 0
	)
	private BlockPos butter$above(BlockPos pos, Operation<BlockPos> original) {
		PositionRing ring = butter$positions;
		return ring != null ? ring.relative(pos, Direction.UP) : original.call(pos);
	}

	@WrapOperation(method = "tesselate", at = @At(value = "INVOKE", target = "Lnet/minecraft/core/BlockPos;north()Lnet/minecraft/core/BlockPos;"), require = 0)
	private BlockPos butter$north(BlockPos pos, Operation<BlockPos> original) {
		PositionRing ring = butter$positions;
		return ring != null ? ring.relative(pos, Direction.NORTH) : original.call(pos);
	}

	@WrapOperation(method = "tesselate", at = @At(value = "INVOKE", target = "Lnet/minecraft/core/BlockPos;south()Lnet/minecraft/core/BlockPos;"), require = 0)
	private BlockPos butter$south(BlockPos pos, Operation<BlockPos> original) {
		PositionRing ring = butter$positions;
		return ring != null ? ring.relative(pos, Direction.SOUTH) : original.call(pos);
	}

	@WrapOperation(method = "tesselate", at = @At(value = "INVOKE", target = "Lnet/minecraft/core/BlockPos;east()Lnet/minecraft/core/BlockPos;"), require = 0)
	private BlockPos butter$east(BlockPos pos, Operation<BlockPos> original) {
		PositionRing ring = butter$positions;
		return ring != null ? ring.relative(pos, Direction.EAST) : original.call(pos);
	}

	@WrapOperation(method = "tesselate", at = @At(value = "INVOKE", target = "Lnet/minecraft/core/BlockPos;west()Lnet/minecraft/core/BlockPos;"), require = 0)
	private BlockPos butter$west(BlockPos pos, Operation<BlockPos> original) {
		PositionRing ring = butter$positions;
		return ring != null ? ring.relative(pos, Direction.WEST) : original.call(pos);
	}
}
