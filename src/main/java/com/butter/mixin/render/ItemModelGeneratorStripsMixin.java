package com.butter.mixin.render;

import com.butter.opt.render.item.ItemSideStrips;
import net.minecraft.client.renderer.block.dispatch.ModelState;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.cuboid.ItemModelGenerator;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Generated item models get their side faces as merged strips ({@link ItemSideStrips}). */
@Mixin(ItemModelGenerator.class)
public class ItemModelGeneratorStripsMixin {
	@Inject(method = "bakeSideFaces", at = @At("HEAD"), cancellable = true)
	private static void butter$bakeStrips(QuadCollection.Builder builder, ModelBaker.Interner interner, ModelState state, BakedQuad.MaterialInfo material, CallbackInfo ci) {
		if (ItemSideStrips.isEnabled() && ItemSideStrips.bake(builder, interner, state, material)) {
			ci.cancel();
		}
	}
}
