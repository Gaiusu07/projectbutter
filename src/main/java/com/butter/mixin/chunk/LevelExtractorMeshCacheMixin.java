package com.butter.mixin.chunk;

import com.butter.opt.chunk.cache.SectionMeshCache;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Rebuilding everything on request must really rebuild, also what the mesh cache holds. */
@Mixin(LevelExtractor.class)
public class LevelExtractorMeshCacheMixin {
	@Inject(method = "allChanged", at = @At("HEAD"))
	private void butter$forgetMeshes(CallbackInfo ci) {
		SectionMeshCache.getInstance().onEverythingRebuilt(Minecraft.getInstance());
	}
}
