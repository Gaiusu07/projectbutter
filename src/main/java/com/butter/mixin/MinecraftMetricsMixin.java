package com.butter.mixin;

import com.butter.metrics.ButterMetrics;
import com.butter.learning.WorldPatternLearner;
import com.butter.opt.pacing.FramePacingBudget;
import net.minecraft.client.Minecraft;
import com.butter.metrics.FocusStackSampler;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Measures full client frame duration around {@code Minecraft.runTick(boolean)}.
 */
@Mixin(value = Minecraft.class, priority = 500)
public class MinecraftMetricsMixin {
	@Unique
	private long butter$frameStartNanos;

	@Inject(method = "runTick", at = @At("HEAD"))
	private void butter$onRunTickHead(boolean renderLevel, CallbackInfo ci) {
		long now = System.nanoTime();
		butter$frameStartNanos = now;
		FramePacingBudget.getInstance().beginFrame(now);
	}

	/** Marks the client tick for the focus sampler (where the client tick goes, logged on world exit). */
	@WrapMethod(method = "tick", require = 0)
	private void butter$focusClientTick(Operation<Void> original) {
		FocusStackSampler sampler = FocusStackSampler.getInstance();
		int prev = sampler.enter(FocusStackSampler.CLIENT_TICK);
		try {
			original.call();
		} finally {
			sampler.exit(prev);
		}
	}

	@Inject(method = "runTick", at = @At("RETURN"))
	private void butter$onRunTickReturn(boolean renderLevel, CallbackInfo ci) {
		long elapsed = System.nanoTime() - butter$frameStartNanos;
		FramePacingBudget.getInstance().endFrame(elapsed);
		ButterMetrics.getInstance().recordFrame(elapsed);
		WorldPatternLearner.getInstance().recordFrameNanos(elapsed);
	}
}
