package com.butter.mixin.pacing;

import com.butter.opt.pacing.LowLatencyPacer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Low latency mode's two moments in a frame: before input is read, and the submit of the frame's commands. */
@Mixin(Minecraft.class)
public class LowLatencyFrameMixin {
	@Inject(
		method = "run",
		at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;pollEvents(Lcom/mojang/blaze3d/platform/SDLEventHandler;)V")
	)
	private void butter$beforeInput(CallbackInfo ci) {
		LowLatencyPacer.onFrameStart();
	}

	@WrapOperation(
		method = "renderFrame",
		at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;submit()V")
	)
	private void butter$submit(CommandEncoder encoder, Operation<Void> original) {
		LowLatencyPacer.onBeforeSubmit(encoder);
		original.call(encoder);
		LowLatencyPacer.onAfterSubmit();
	}
}
