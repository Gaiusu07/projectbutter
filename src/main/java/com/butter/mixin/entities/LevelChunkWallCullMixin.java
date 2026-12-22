package com.butter.mixin.entities;

import com.butter.opt.entities.WallCuller;
import com.butter.opt.particles.ParticleBlocks;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** A solid block went away on the client: what it hid may show now. Any change may be to a block that glows. */
@Mixin(LevelChunk.class)
public class LevelChunkWallCullMixin {
	@Shadow
	@Final
	private Level level;

	/** Returns the state that was there, or null when nothing changed. */
	@ModifyReturnValue(method = "setBlockState", at = @At("RETURN"))
	private BlockState butter$onSolidBlockGone(BlockState old, @Local(argsOnly = true) BlockState state) {
		if (old != null && level.isClientSide()) {
			ParticleBlocks.onLightChanged();
			if (old.isSolidRender() && !state.isSolidRender()) {
				WallCuller.getInstance().onBlocksOpened();
			}
		}
		return old;
	}
}
