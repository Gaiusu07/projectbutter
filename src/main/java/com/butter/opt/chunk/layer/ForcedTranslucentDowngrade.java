package com.butter.opt.chunk.layer;

import com.butter.config.ButterConfigManager;
import com.mojang.blaze3d.platform.Transparency;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.resources.model.cuboid.CuboidFace;
import net.minecraft.client.resources.model.sprite.Material;

import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;

/**
 * Translucent quads whose texture region is fully opaque go to the solid layer.
 *
 * <p>Since 26.x vanilla already picks each baked quad's layer from the pixels its UVs cover
 * ({@code FaceBakery.computeMaterialTransparency} through {@code SpriteContents.computeTransparency}),
 * which is what Sodium used to do itself. The one exception is a material marked
 * {@code force_translucent} in the model: that quad is translucent whatever its pixels are. Vanilla
 * marks every glass block, glass pane and redstone dust model that way, so the plain glass pane's
 * edge strip, whose pixels are all opaque, is drawn, sorted and blended as translucent.
 *
 * <p>Here a forced quad whose region has no clear and no partly transparent pixel (in any animation
 * frame) gets {@code Transparency.NONE}, so the solid layer, exactly the answer vanilla gives the
 * same quad without the flag. A region with clear or partly transparent pixels keeps the flag:
 * cutout would draw it differently in the distance, where mipmaps blend those pixels.
 */
public final class ForcedTranslucentDowngrade {
	private static final LongAdder FORCED = new LongAdder();
	private static final LongAdder DOWNGRADED = new LongAdder();

	private ForcedTranslucentDowngrade() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.vulkanChunk.opaqueTranslucentToSolid;
	}

	/** Returns {@link Transparency#NONE} for a forced quad over opaque pixels, else null (vanilla's answer). */
	public static Transparency resolve(Material.Baked material, CuboidFace.UVs uvs) {
		if (!material.forceTranslucent() || !isEnabled()) {
			return null;
		}
		FORCED.increment();
		Transparency pixels;
		try {
			SpriteContents contents = material.sprite().contents();
			pixels = contents.computeTransparency(
				Math.min(uvs.minU(), uvs.maxU()) / 16.0f,
				Math.min(uvs.minV(), uvs.maxV()) / 16.0f,
				Math.max(uvs.minU(), uvs.maxU()) / 16.0f,
				Math.max(uvs.minV(), uvs.maxV()) / 16.0f
			);
		} catch (RuntimeException e) {
			return null;
		}
		if (!pixels.isOpaque()) {
			return null;
		}
		DOWNGRADED.increment();
		return Transparency.NONE;
	}

	public static String statsText() {
		long forced = FORCED.sum();
		if (!isEnabled()) {
			return "Translúcidos forçados -> desligado" + System.lineSeparator();
		}
		return String.format(Locale.ROOT, "Translúcidos forçados -> %d de %d faces assadas foram para a camada sólida (pixels opacos)%n",
			DOWNGRADED.sum(), forced);
	}
}
