package com.butter.mixin.gui;

import com.butter.opt.gui.HudElementCache;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.renderer.state.gui.GuiItemRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.gui.GuiTextRenderState;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Feeds {@link HudElementCache} the calls a HUD element makes while it is being recorded. */
@Mixin(GuiRenderState.class)
public class GuiRenderStateRecordMixin {
	@Inject(method = "addItem", at = @At("HEAD"))
	private void butter$recordItem(GuiItemRenderState state, CallbackInfo ci) {
		HudElementCache cache = HudElementCache.getInstance();
		if (cache.isRecording()) {
			cache.recordItem(state);
		}
	}

	@Inject(method = "addText", at = @At("HEAD"))
	private void butter$recordText(GuiTextRenderState state, CallbackInfo ci) {
		HudElementCache cache = HudElementCache.getInstance();
		if (cache.isRecording()) {
			cache.recordText(state);
		}
	}

	@Inject(method = "addGuiElement", at = @At("HEAD"))
	private void butter$recordElement(GuiElementRenderState state, CallbackInfo ci) {
		HudElementCache cache = HudElementCache.getInstance();
		if (cache.isRecording()) {
			cache.recordElement(state);
		}
	}

	@Inject(method = "addPicturesInPictureState", at = @At("HEAD"))
	private void butter$recordPip(PictureInPictureRenderState state, CallbackInfo ci) {
		HudElementCache.getInstance().recordUnsupported();
	}

	@Inject(method = "blurBeforeThisStratum", at = @At("HEAD"))
	private void butter$recordBlur(CallbackInfo ci) {
		HudElementCache.getInstance().recordUnsupported();
	}

	@Inject(method = "nextStratum", at = @At("HEAD"))
	private void butter$recordNextStratum(CallbackInfo ci) {
		HudElementCache cache = HudElementCache.getInstance();
		if (cache.isRecording()) {
			cache.recordNextStratum();
		}
	}

	@Inject(method = "up", at = @At("HEAD"))
	private void butter$recordUp(CallbackInfo ci) {
		HudElementCache cache = HudElementCache.getInstance();
		if (cache.isRecording()) {
			cache.recordUp();
		}
	}
}
