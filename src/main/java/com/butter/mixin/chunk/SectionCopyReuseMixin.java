package com.butter.mixin.chunk;

import com.butter.opt.chunk.SectionCopyPool;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.renderer.chunk.SectionCopy;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Uses the copy another build already has of the same, unchanged section ({@link SectionCopyPool}). */
@Mixin(SectionCopy.class)
public class SectionCopyReuseMixin {
	@WrapOperation(
		method = "<init>",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/chunk/PalettedContainer;copy()Lnet/minecraft/world/level/chunk/PalettedContainer;"),
		require = 0
	)
	private PalettedContainer<BlockState> butter$reuseCopy(PalettedContainer<BlockState> source, Operation<PalettedContainer<BlockState>> original) {
		PalettedContainer<BlockState> copy = SectionCopyPool.find(source);
		if (copy == null) {
			copy = original.call(source);
			SectionCopyPool.keep(source, copy);
		}
		return copy;
	}
}
