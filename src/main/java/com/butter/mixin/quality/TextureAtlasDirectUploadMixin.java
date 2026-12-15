package com.butter.mixin.quality;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import java.util.List;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Vanilla fills an atlas by creating one GPU texture per static sprite (with a view per mip level), uploading the
 * sprite into it, and drawing it into the atlas with a blit pipeline; a modpack's load creates tens of thousands of
 * these, and mods that build atlases while playing create them mid-frame. When no sprite has padding (padding only
 * exists with anisotropic filtering), that draw is a texel-exact copy: nearest sampling, no blending, a quad matching
 * the sprite's mip-level rectangle. So each mip level is written straight into the atlas instead, with the same
 * pixels. Any padded sprite, or an image whose size does not match its sprite, leaves the whole atlas to vanilla.
 */
@Mixin(TextureAtlas.class)
public abstract class TextureAtlasDirectUploadMixin extends AbstractTexture {
	@Shadow
	private List<TextureAtlasSprite> sprites;

	@Shadow
	private int maxMipLevel;

	@Shadow
	private void uploadAnimationFrames() {
		throw new AssertionError();
	}

	@Inject(method = "uploadInitialContents", at = @At("HEAD"), cancellable = true, require = 0)
	private void butter$uploadStaticSpritesDirectly(CallbackInfo ci) {
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled || !config.pacing.directAtlasUpload || this.texture == null || this.sprites == null) {
			return;
		}
		int levels = this.maxMipLevel;
		for (TextureAtlasSprite sprite : this.sprites) {
			if (sprite.isAnimated()) {
				continue;
			}
			if (((TextureAtlasSpriteAccessor) sprite).butter$getPadding() != 0) {
				return;
			}
			SpriteContents contents = sprite.contents();
			NativeImage[] mips = ((SpriteContentsMipsAccessor) contents).butter$getByMipLevel();
			if (mips == null || mips.length <= levels) {
				return;
			}
			for (int level = 0; level <= levels; level++) {
				NativeImage image = mips[level];
				if (image == null || image.getWidth() != contents.width() >> level || image.getHeight() != contents.height() >> level
					|| (sprite.getX() & ((1 << level) - 1)) != 0 || (sprite.getY() & ((1 << level) - 1)) != 0) {
					return;
				}
			}
		}
		CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
		for (TextureAtlasSprite sprite : this.sprites) {
			if (sprite.isAnimated()) {
				continue;
			}
			NativeImage[] mips = ((SpriteContentsMipsAccessor) sprite.contents()).butter$getByMipLevel();
			for (int level = 0; level <= levels; level++) {
				encoder.writeToTexture(this.texture, mips[level], level, 0, sprite.getX() >> level, sprite.getY() >> level);
			}
		}
		this.uploadAnimationFrames();
		ci.cancel();
	}
}
