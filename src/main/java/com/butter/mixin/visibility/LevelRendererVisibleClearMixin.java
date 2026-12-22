package com.butter.mixin.visibility;

import com.butter.opt.visibility.BlockEntitySections;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Drops {@link BlockEntitySections}' references together with vanilla's, so the old world can be freed. */
@Mixin(LevelRenderer.class)
public class LevelRendererVisibleClearMixin {
	@Inject(method = "clearVisibleSections", at = @At("RETURN"))
	private void butter$clearBlockEntitySections(CallbackInfo ci) {
		BlockEntitySections.onVisibleSectionsChanged();
	}
}
