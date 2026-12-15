package com.butter.mixin.gui;

import com.butter.opt.gui.TextSplitCache;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;

/** Word wrapping through {@link TextSplitCache}. */
@Mixin(Font.class)
public class FontSplitCacheMixin {
	@WrapMethod(method = "split(Lnet/minecraft/network/chat/FormattedText;I)Ljava/util/List;", require = 0)
	private List<FormattedCharSequence> butter$cachedSplit(FormattedText text, int width, Operation<List<FormattedCharSequence>> original) {
		return TextSplitCache.split((Font) (Object) this, text, width, () -> original.call(text, width));
	}
}
