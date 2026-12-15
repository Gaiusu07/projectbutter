package com.butter.mixin.visibility;

import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Exposes cancellation state of {@link SectionRenderDispatcher.RenderSection.SectionTask}
 * for view-weighted queue polling.
 */
@Mixin(SectionRenderDispatcher.RenderSection.SectionTask.class)
public interface SectionTaskAccessor {
	@Accessor("isCancelled")
	AtomicBoolean butter$getIsCancelled();
}
