package com.butter.mixin;

import net.minecraft.ChatFormatting;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * {@code stripFormatting} runs a regex replace over the whole string. Every formatting code starts
 * with the section sign, so a string without one comes back unchanged (vanilla's
 * {@code Matcher.replaceAll} returns the same string when nothing matches). Mods call it per
 * entity per frame (FrozenLib stores every entity's plain name during extraction).
 */
@Mixin(ChatFormatting.class)
public class ChatFormattingStripMixin {
	@Inject(method = "stripFormatting", at = @At("HEAD"), cancellable = true, require = 0)
	private static void butter$skipPlainStrings(String input, CallbackInfoReturnable<String> cir) {
		if (input != null && input.indexOf('§') < 0) {
			cir.setReturnValue(input);
		}
	}
}
