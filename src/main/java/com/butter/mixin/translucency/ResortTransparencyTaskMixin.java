package com.butter.mixin.translucency;

import com.butter.opt.translucency.AsyncTranslucencySorter;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Replaces worker-thread {@code ResortTransparencyTask} sorting with Butter's primitive
 * Radix/Insertion sorter and index-only Vulkan arena upload when enabled.
 */
@Mixin(
	targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$ResortTransparencyTask",
	priority = 1150
)
public class ResortTransparencyTaskMixin {
	@Shadow
	@Final
	private SectionRenderDispatcher.RenderSection this$1;

	@Shadow
	@Final
	private CompiledSectionMesh compiledSectionMesh;

	@Inject(method = "doTask", at = @At("HEAD"), cancellable = true)
	private void butter$onDoTaskHead(
		SectionBufferBuilderPack pack,
		CallbackInfoReturnable<SectionRenderDispatcher.RenderSection.SectionTask.SectionTaskResult> cir
	) {
		try {
			AsyncTranslucencySorter sorter = AsyncTranslucencySorter.getInstance();
			sorter.onAsyncSortBegin();
			if (this$1 != null
				&& compiledSectionMesh != null
				&& sorter.executeWorkerResort(this$1, compiledSectionMesh)) {
				cir.setReturnValue(SectionRenderDispatcher.RenderSection.SectionTask.SectionTaskResult.SUCCESSFUL);
			}
		} catch (Throwable t) {
			AsyncTranslucencySorter.getInstance().tripFallback("ResortTransparencyTask.doTask#HEAD", t);
		}
	}

	@Inject(method = "doTask", at = @At("RETURN"))
	private void butter$onDoTaskReturn(
		SectionBufferBuilderPack pack,
		CallbackInfoReturnable<SectionRenderDispatcher.RenderSection.SectionTask.SectionTaskResult> cir
	) {
		try {
			SectionRenderDispatcher.RenderSection.SectionTask.SectionTaskResult result = cir.getReturnValue();
			boolean succeeded = result == SectionRenderDispatcher.RenderSection.SectionTask.SectionTaskResult.SUCCESSFUL;
			long sectionNode = this$1 != null ? this$1.getSectionNode() : 0L;
			AsyncTranslucencySorter.getInstance().onAsyncSortComplete(sectionNode, succeeded && this$1 != null);
		} catch (Throwable t) {
			AsyncTranslucencySorter.getInstance().tripFallback("ResortTransparencyTask.doTask#RETURN", t);
		}
	}
}
