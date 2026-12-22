package com.butter.mixin.visibility;

import com.butter.opt.visibility.BlockEntitySections;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Block entities are looked for only in the visible sections that have some ({@link BlockEntitySections}). */
@Mixin(LevelExtractor.class)
public class LevelExtractorBlockEntitySectionsMixin {
	@ModifyExpressionValue(
		method = "extractVisibleBlockEntities",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;visibleSections()Lit/unimi/dsi/fastutil/objects/ObjectArrayList;")
	)
	private ObjectArrayList<SectionRenderDispatcher.RenderSection> butter$onlySectionsWithBlockEntities(
		ObjectArrayList<SectionRenderDispatcher.RenderSection> visible
	) {
		return BlockEntitySections.of(visible);
	}
}
