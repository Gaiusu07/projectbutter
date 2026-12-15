package com.butter.mixin.network;

import com.butter.opt.pacing.PacketPacing;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.multiplayer.ChunkBatchSizeCalculator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Times chunk batches by handling time while packets are spread over frames ({@link PacketPacing}). */
@Mixin(ChunkBatchSizeCalculator.class)
public class ChunkBatchClockMixin {
	@WrapOperation(method = {"onBatchStart", "onBatchFinished"}, at = @At(value = "INVOKE", target = "Lnet/minecraft/util/Util;getNanos()J"))
	private long butter$handlingClock(Operation<Long> original) {
		return PacketPacing.batchClock(original.call());
	}
}
