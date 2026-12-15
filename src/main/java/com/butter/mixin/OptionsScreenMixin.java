package com.butter.mixin;

import com.butter.config.ButterConfigManager;
import com.butter.ui.ButterConfigScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Supplier;

/**
 * Redirects the native "Video Settings..." button in {@link OptionsScreen} to {@link ButterConfigScreen}.
 */
@Mixin(value = OptionsScreen.class, priority = 1100)
public class OptionsScreenMixin {
	@Shadow
	@Final
	private static Component VIDEO;

	@Inject(method = "openScreenButton", at = @At("HEAD"), cancellable = true)
	private void butter$replaceVideoSettingsButton(
		Component title,
		Supplier<Screen> screenFactory,
		CallbackInfoReturnable<Button> cir
	) {
		if ((title == VIDEO || VIDEO.equals(title)) && ButterConfigManager.get().general.replaceVideoSettingsButton) {
			Screen self = (Screen) (Object) this;
			cir.setReturnValue(
				Button.builder(title, btn -> Minecraft.getInstance().gui.setScreen(new ButterConfigScreen(self)))
					.build()
			);
		}
	}
}
