package com.butter.mixin.gui;

import com.butter.opt.gui.HudElementCache;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.fabricmc.fabric.impl.client.rendering.hud.HudLayer;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Every HUD element, vanilla or modded, is extracted from Fabric's root layers by id; this is the
 * one place where each can be timed and, if it is a heavy mod element, throttled.
 */
@Pseudo
@Mixin(targets = "net.fabricmc.fabric.impl.client.rendering.hud.HudElementRegistryImpl$RootLayer")
public class HudLayerCacheMixin {
	@WrapOperation(
		method = "extractRenderState",
		at = @At(
			value = "INVOKE",
			target = "Lnet/fabricmc/fabric/api/client/rendering/v1/hud/HudElement;extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V"
		),
		require = 0
	)
	private void butter$cacheHudElement(
		HudElement element,
		GuiGraphicsExtractor graphics,
		DeltaTracker delta,
		Operation<Void> original,
		@Local HudLayer layer
	) {
		HudElementCache.getInstance().extract(
			layer != null ? layer.id() : null,
			((GuiGraphicsExtractorStateAccessor) graphics).butter$getGuiRenderState(),
			() -> original.call(element, graphics, delta)
		);
	}
}
