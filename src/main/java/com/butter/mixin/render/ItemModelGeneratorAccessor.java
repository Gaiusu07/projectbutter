package com.butter.mixin.render;

import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.resources.model.cuboid.ItemModelGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Vanilla's per-pixel transparency test for item side faces (other mods may adjust it). */
@Mixin(ItemModelGenerator.class)
public interface ItemModelGeneratorAccessor {
	@Invoker("isTransparent")
	static boolean butter$isTransparent(SpriteContents sprite, int frame, int x, int y, int width, int height) {
		throw new AssertionError();
	}
}
