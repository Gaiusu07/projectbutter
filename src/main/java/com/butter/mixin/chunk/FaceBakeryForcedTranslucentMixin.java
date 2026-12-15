package com.butter.mixin.chunk;

import com.butter.opt.chunk.layer.ForcedTranslucentDowngrade;
import com.mojang.blaze3d.platform.Transparency;
import net.minecraft.client.resources.model.cuboid.CuboidFace;
import net.minecraft.client.resources.model.cuboid.FaceBakery;
import net.minecraft.client.resources.model.sprite.Material;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Forced-translucent faces over fully opaque pixels bake as solid ({@link ForcedTranslucentDowngrade}). */
@Mixin(FaceBakery.class)
public class FaceBakeryForcedTranslucentMixin {
	@Inject(method = "computeMaterialTransparency", at = @At("HEAD"), cancellable = true)
	private static void butter$opaqueForcedToSolid(Material.Baked material, CuboidFace.UVs uvs, CallbackInfoReturnable<Transparency> cir) {
		Transparency resolved = ForcedTranslucentDowngrade.resolve(material, uvs);
		if (resolved != null) {
			cir.setReturnValue(resolved);
		}
	}
}
