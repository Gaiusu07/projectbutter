package com.butter.mixin.chunk;

import com.butter.core.ButterClientMod;
import com.butter.opt.chunk.ChunkMeshBufferPool;
import com.butter.opt.chunk.VulkanChunkUploadCoalescer;
import com.butter.opt.chunk.buffer.RegionBufferPool;
import com.butter.opt.chunk.buffer.SharedQuadIndexBuffer;
import com.butter.opt.chunk.mesh.ButterTerrainMesher;
import com.butter.opt.chunk.region.TerrainRenderRegionManager;
import com.butter.opt.pacing.FramePacingBudget;
import com.butter.opt.translucency.AsyncTranslucencySorter;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Times vanilla's {@link SectionRenderDispatcher#uploadTerrainBuffersToGpu} and tears down
 * Butter's terrain state on dispose. Butter's own region uploads are flushed earlier in the
 * frame, before draw preparation (see {@code LevelRendererRegionBatchMixin}), because this
 * method runs after the frame's draw commands were built but before they execute.
 */
@Mixin(value = SectionRenderDispatcher.class, priority = 1100)
public class SectionRenderDispatcherMixin {
	@Unique
	private long butter$uploadStartNanos = 0L;

	@Inject(method = "uploadTerrainBuffersToGpu", at = @At("HEAD"))
	private void butter$onUploadTerrainHead(CallbackInfo ci) {
		butter$uploadStartNanos = System.nanoTime();
	}

	@Inject(method = "uploadTerrainBuffersToGpu", at = @At("RETURN"))
	private void butter$onUploadTerrainReturn(CallbackInfo ci) {
		long start = butter$uploadStartNanos;
		butter$uploadStartNanos = 0L;
		if (start > 0L) {
			FramePacingBudget.getInstance().recordMeshUploadNanos(System.nanoTime() - start);
		}
	}

	@Inject(method = "dispose", at = @At("HEAD"))
	private void butter$onDisposeHead(CallbackInfo ci) {
		try {
			VulkanChunkUploadCoalescer.getInstance().reset();
			TerrainRenderRegionManager.getInstance().reset();
			RegionBufferPool.getInstance().reset();
			SharedQuadIndexBuffer.getInstance().close();
			AsyncTranslucencySorter.getInstance().reset();
			ButterTerrainMesher.getInstance().reset();
			ChunkMeshBufferPool.getInstance().closeAll();
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] SectionRenderDispatcher dispose cleanup error.", t);
		}
	}
}
