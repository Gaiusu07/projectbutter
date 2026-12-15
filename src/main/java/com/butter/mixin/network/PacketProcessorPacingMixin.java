package com.butter.mixin.network;

import com.butter.opt.pacing.PacketPacing;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.network.PacketProcessor;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Queue;

/** Per-frame time budget for the client's packet queue ({@link PacketPacing}). */
@Mixin(PacketProcessor.class)
public class PacketProcessorPacingMixin {
	@Shadow
	@Final
	private Queue<?> packetsToBeHandled;

	@Inject(method = "processQueuedPackets", at = @At("HEAD"))
	private void butter$beginDrain(CallbackInfo ci) {
		PacketPacing.beginDrain((PacketProcessor) (Object) this);
	}

	@WrapOperation(method = "processQueuedPackets", at = @At(value = "INVOKE", target = "Ljava/util/Queue;isEmpty()Z"))
	private boolean butter$budgetedIsEmpty(Queue<?> queue, Operation<Boolean> original) {
		return PacketPacing.checkEmpty(original.call(queue));
	}

	@Inject(method = "processQueuedPackets", at = @At("RETURN"))
	private void butter$endDrain(CallbackInfo ci) {
		PacketPacing.endDrain(!this.packetsToBeHandled.isEmpty());
	}
}
