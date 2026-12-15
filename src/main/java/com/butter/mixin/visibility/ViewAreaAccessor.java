package com.butter.mixin.visibility;

import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Zero-allocation invoker for {@link ViewArea#getRenderSection(long)} so
 * {@link com.butter.opt.visibility.ViewDrivenVisibilityEngine} can traverse through
 * empty air sections without allocating {@code BlockPos} objects.
 */
@Mixin(ViewArea.class)
public interface ViewAreaAccessor {
	@Invoker("getRenderSection")
	SectionRenderDispatcher.RenderSection butter$getRenderSection(long sectionNode);
}
