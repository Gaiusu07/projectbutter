package com.butter.mixin.chunk;

import com.butter.opt.chunk.mesh.LeanMeshCulling;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Fluid surfaces that nothing can see are left out ({@link LeanMeshCulling#isFluidSurfaceHidden}). */
@Mixin(FluidRenderer.class)
public class FluidRendererHiddenSurfaceMixin {
	@WrapOperation(
		method = "tesselate",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/block/FluidRenderer;isFaceOccludedByNeighbor(Lnet/minecraft/core/Direction;FLnet/minecraft/world/level/block/state/BlockState;)Z"
		)
	)
	private boolean butter$hideEnclosedSurface(
		Direction direction, float height, BlockState neighbor, Operation<Boolean> original,
		@Local(argsOnly = true) BlockAndTintGetter level,
		@Local(argsOnly = true) BlockPos pos,
		@Local(argsOnly = true) FluidState fluidState
	) {
		boolean occluded = original.call(direction, height, neighbor);
		if (occluded || direction != Direction.UP) {
			return occluded;
		}
		return LeanMeshCulling.isFluidSurfaceHidden(level, pos, fluidState, neighbor);
	}
}
