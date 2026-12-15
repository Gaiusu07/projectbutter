package com.butter.mixin;

import com.butter.metrics.ButterMetrics;
import com.butter.metrics.FramePhase;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Times HUD/GUI state extraction (mods' HUD elements, minimaps, overlays) inside
 * {@link FramePhase#EXTRACT}.
 */
@Mixin(value = GameRenderer.class, priority = 500)
public class GameRendererPhaseMixin {
	@WrapOperation(
		method = "extract",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Gui;extractRenderState(Lnet/minecraft/client/DeltaTracker;ZZ)V"),
		require = 0
	)
	private void butter$timeGuiExtract(Gui gui, DeltaTracker deltaTracker, boolean a, boolean b, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(gui, deltaTracker, a, b);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.EXTRACT_GUI, t);
		}
	}

	@WrapOperation(
		method = "render",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/render/GuiRenderer;render()V"),
		require = 0
	)
	private void butter$timeGuiRender(GuiRenderer guiRenderer, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(guiRenderer);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.RENDER_GUI, t);
		}
	}
}
