package com.butter.mixin.gui;

import com.butter.opt.gui.TooltipCache;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;

/** The hovered item's tooltip lines through {@link TooltipCache}. */
@Mixin(Screen.class)
public class ScreenTooltipCacheMixin {
	@WrapMethod(method = "getTooltipFromItem", require = 0)
	private static List<Component> butter$cachedTooltip(Minecraft mc, ItemStack stack, Operation<List<Component>> original) {
		return TooltipCache.get(mc, stack, () -> original.call(mc, stack));
	}
}
