package com.butter.mixin.server.pathing;

import com.butter.opt.server.PathTweaks;
import net.minecraft.core.Holder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Tags were bound again: path types cached per block state may be out of date ({@link PathTweaks}). */
@Mixin(Holder.Reference.class)
public abstract class HolderTagEpochMixin {
	@Inject(method = "bindTags", at = @At("HEAD"))
	private void butter$tagsChanged(CallbackInfo ci) {
		PathTweaks.tagsChanged();
	}
}
