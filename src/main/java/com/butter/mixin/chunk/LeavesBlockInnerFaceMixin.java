package com.butter.mixin.chunk;

import com.butter.opt.chunk.LeafFaceCulling;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Fancy (cutout) leaves draw every face between two leaf blocks; fast leaves skip them. With
 * leaf mode Fast (leafCullingMode 2) Butter skips them while keeping the cutout textures, like the
 * "More Culling" leaves mode: the outside of a canopy looks the same, its hidden inside is gone.
 */
@Mixin(LeavesBlock.class)
public class LeavesBlockInnerFaceMixin {
	@Inject(method = "skipRendering", at = @At("HEAD"), cancellable = true)
	private void butter$skipLeafToLeafFace(BlockState state, BlockState adjacent, Direction direction, CallbackInfoReturnable<Boolean> cir) {
		if (LeafFaceCulling.enabled && adjacent.getBlock() instanceof LeavesBlock) {
			cir.setReturnValue(true);
		}
	}
}
