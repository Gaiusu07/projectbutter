package com.butter.mixin.server.sleep;

import com.butter.opt.server.SleepingTicker;
import com.butter.opt.server.SleepyBlockEntity;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Tells each block entity which ticker wrapper ticks it, whenever vanilla creates or rebinds one. */
@Mixin(LevelChunk.class)
public class LevelChunkTickerLinkMixin {
	@Inject(method = "lambda$updateBlockEntityTicker$0", at = @At("RETURN"))
	private void butter$link(CallbackInfoReturnable<Object> cir, @Local(argsOnly = true) BlockEntity blockEntity) {
		if (cir.getReturnValue() instanceof SleepingTicker ticker && blockEntity instanceof SleepyBlockEntity sleepy) {
			sleepy.butter$setTicker(ticker);
		}
	}
}
