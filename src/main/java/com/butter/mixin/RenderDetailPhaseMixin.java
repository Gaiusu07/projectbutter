package com.butter.mixin;

import com.butter.metrics.ButterMetrics;
import com.butter.metrics.FramePhase;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import org.spongepowered.asm.mixin.Mixin;

/** Times the occlusion graph's bookkeeping of loaded and empty chunks (hitch log detail). */
@Mixin(value = SectionOcclusionGraph.class, priority = 500)
public class RenderDetailPhaseMixin {
	@WrapMethod(method = "updateLoadedChunks", require = 0)
	private void butter$timeLoadedChunks(LongOpenHashSet added, LongOpenHashSet removed, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(added, removed);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.EXTRACT_CHUNK_TRACKING, t);
		}
	}

	@WrapMethod(method = "updateEmptySections", require = 0)
	private void butter$timeEmptySections(LongOpenHashSet added, LongOpenHashSet removed, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(added, removed);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.EXTRACT_CHUNK_TRACKING, t);
		}
	}
}
