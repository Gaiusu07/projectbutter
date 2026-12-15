package com.butter.mixin.render;

import com.butter.config.ButterConfigManager;
import com.mojang.renderpearl.api.device.GpuSurface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collection;

/**
 * Adaptive VSync: with VSync on the game asks for FIFO, where a frame that misses the screen's
 * refresh waits for the next one (60 FPS drops straight to 30 for that frame). FIFO_RELAXED shows a
 * late frame at once instead (a brief tear) and behaves like FIFO otherwise. Used only when the
 * driver offers it; takes effect when the window's swapchain is next set up (VSync toggle, resize,
 * restart).
 */
@Mixin(GpuSurface.PresentMode.class)
public class AdaptiveVsyncMixin {
	@Inject(method = "getSupportedVsyncMode", at = @At("HEAD"), cancellable = true)
	private static void butter$relaxed(Collection<GpuSurface.PresentMode> supported, boolean vsync, CallbackInfoReturnable<GpuSurface.PresentMode> cir) {
		var config = ButterConfigManager.get();
		if (vsync && config.general.modEnabled && config.pacing.adaptiveVsync
			&& supported.contains(GpuSurface.PresentMode.FIFO_RELAXED)) {
			cir.setReturnValue(GpuSurface.PresentMode.FIFO_RELAXED);
		}
	}
}
