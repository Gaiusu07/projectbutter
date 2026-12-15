package com.butter.mixin.render;

import com.butter.opt.render.direct.QuadFastPaths;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.gui.font.glyphs.BakedSheetGlyph;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Text glyph quads written whole (same corners, uvs, color and light as vanilla's render). */
@Mixin(BakedSheetGlyph.class)
public class BakedSheetGlyphDirectMixin {
	@Shadow @Final private float u0;
	@Shadow @Final private float u1;
	@Shadow @Final private float v0;
	@Shadow @Final private float v1;
	@Shadow @Final private float left;
	@Shadow @Final private float right;
	@Shadow @Final private float up;
	@Shadow @Final private float down;

	@Shadow
	private float shearTop() {
		throw new AssertionError();
	}

	@Shadow
	private float shearBottom() {
		throw new AssertionError();
	}

	@Shadow
	private static float extraThickness(boolean bold) {
		throw new AssertionError();
	}

	@Inject(method = "render", at = @At("HEAD"), cancellable = true)
	private void butter$renderDirect(boolean italic, float x, float y, float z, Matrix4fc matrix, VertexConsumer consumer, int color, boolean bold, int light, CallbackInfo ci) {
		float x0 = x + left;
		float x1 = x + right;
		float yTop = y + up;
		float yBottom = y + down;
		float shearTop = italic ? shearTop() : 0.0f;
		float shearBottom = italic ? shearBottom() : 0.0f;
		float thick = extraThickness(bold);
		if (QuadFastPaths.glyphQuad(consumer, matrix,
			x0 + shearTop - thick, yTop - thick,
			x0 + shearBottom - thick, yBottom + thick,
			x1 + shearBottom + thick, yBottom + thick,
			x1 + shearTop + thick, yTop - thick,
			z, color, light, u0, v0, u1, v1)) {
			ci.cancel();
		}
	}
}
