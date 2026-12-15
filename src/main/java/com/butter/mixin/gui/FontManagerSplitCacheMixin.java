package com.butter.mixin.gui;

import com.butter.opt.gui.TextSplitCache;
import net.minecraft.client.gui.font.FontManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Fonts reloaded (resource packs, language) or their options changed (forced Unicode, Japanese glyph variants). */
@Mixin(FontManager.class)
public class FontManagerSplitCacheMixin {
	@Inject(method = "apply", at = @At("RETURN"), require = 0)
	private void butter$fontsReloaded(CallbackInfo ci) {
		TextSplitCache.invalidate();
	}

	@Inject(method = "updateOptions", at = @At("RETURN"), require = 0)
	private void butter$fontOptionsChanged(CallbackInfo ci) {
		TextSplitCache.invalidate();
	}
}
