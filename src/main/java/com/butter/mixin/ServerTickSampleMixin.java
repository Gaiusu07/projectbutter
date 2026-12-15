package com.butter.mixin;

import com.butter.metrics.FocusStackSampler;
import java.util.function.BooleanSupplier;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Marks the integrated server's tick for {@link FocusStackSampler} ("Where the integrated server tick goes"). */
@Mixin(MinecraftServer.class)
public class ServerTickSampleMixin {
	@Inject(method = "tickServer", at = @At("HEAD"))
	private void butter$serverTickStart(BooleanSupplier haveTime, CallbackInfo ci) {
		FocusStackSampler.getInstance().serverTickStart();
	}

	@Inject(method = "tickServer", at = @At("RETURN"))
	private void butter$serverTickEnd(BooleanSupplier haveTime, CallbackInfo ci) {
		FocusStackSampler.getInstance().serverTickEnd();
	}
}
