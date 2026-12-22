package com.butter.mixin.chunk;

import com.butter.opt.chunk.mesh.LeanMeshCulling;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Fluid surfaces that nothing can see are left out ({@link LeanMeshCulling#isFluidSurfaceHidden}). */
@Mixin(FluidRenderer.class)
public class FluidRendererHiddenSurfaceMixin {
	/** The second of the three checks is the one of the top face. */
	@ModifyExpressionValue(
		method = "tesselate",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/block/FluidRenderer;isFaceOccludedByNeighbor(Lnet/minecraft/core/Direction;FLnet/minecraft/world/level/block/state/BlockState;)Z",
			ordinal = 1
		)
	)
	private boolean butter$hideEnclosedSurface(
		boolean occluded,
		@Local(argsOnly = true) BlockAndTintGetter level,
		@Local(argsOnly = true) BlockPos pos,
		@Local(argsOnly = true) FluidState fluidState
	) {
		return occluded || fluidState.isSource() && LeanMeshCulling.isFluidSurfaceHidden(level, pos, fluidState);
	}
}
