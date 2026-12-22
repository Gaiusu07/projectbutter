package com.butter.mixin.chunk;

import com.butter.core.ButterClientMod;
import com.butter.metrics.ButterDiagnostics;
import com.butter.opt.chunk.VulkanChunkUploadCoalescer;
import com.butter.opt.quality.SmartTextureAnimationController;
import com.butter.opt.translucency.AsyncTranslucencySorter;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.nio.ByteBuffer;

/**
 * Routes terrain uploads from {@link SectionRenderDispatcher.RenderSection} to Butter.
 *
 * <p>While Butter owns terrain ({@link VulkanChunkUploadCoalescer#isEnabled()}), each buffer is
 * staged into Butter's region arenas and vanilla's uber-buffer upload is cancelled, so the
 * geometry exists once in VRAM. The coalescer runs vanilla's upload callbacks after its flush,
 * which swaps the new mesh in just as vanilla's own upload would. When Butter does not own
 * terrain, vanilla runs untouched.
 */
@Mixin(value = SectionRenderDispatcher.RenderSection.class, priority = 1100)
public class RenderSectionUploadMixin {
	@Shadow
	private volatile long sectionNode;

	/**
	 * Whether geometry of this section was handed over since its last removal. Most sections are empty, and a
	 * full rebuild resets all of them (over 100,000 at render distance 32): those have nothing to remove.
	 */
	@Unique
	private volatile boolean butter$handedOver;

	@Inject(method = "addSectionBuffersToUberBuffer", at = @At("HEAD"), cancellable = true)
	private void butter$onAddSectionBuffers(
		ChunkSectionLayer layer,
		CompiledSectionMesh compiledMesh,
		ByteBuffer vertexBuffer,
		ByteBuffer indexBuffer,
		CallbackInfoReturnable<Boolean> cir
	) {
		long node = sectionNode;
		boolean translucentResort = layer == ChunkSectionLayer.TRANSLUCENT && vertexBuffer == null && indexBuffer != null;
		if (translucentResort) {
			try {
				AsyncTranslucencySorter.getInstance().onTranslucentIndexBufferUploaded(node);
				ButterDiagnostics.getInstance().recordTranslucentIndexUpload();
			} catch (Throwable t) {
				ButterClientMod.LOGGER.warn("[Butter] Translucent resort bookkeeping failed.", t);
			}
		}

		VulkanChunkUploadCoalescer coalescer = VulkanChunkUploadCoalescer.getInstance();
		if (!coalescer.isEnabled() || layer == null || compiledMesh == null) {
			return;
		}
		RenderSectionAccessor self = (RenderSectionAccessor) this;
		long stageStart = com.butter.metrics.ButterMetrics.getInstance().phaseStart();
		try {
		if (indexBuffer == null) {
			// Vanilla flags the index side done immediately when a layer has no custom index
			// buffer (shared quad indices), whatever happens to the vertices. Without this the
			// mesh never completes, stays UNCOMPILED and blocks occlusion-graph propagation.
			compiledMesh.setIndexBufferUploaded(layer);
		}
		if (vertexBuffer != null) {
			butter$handedOver = true;
			coalescer.stageSubchunkUpload(self, node, layer, compiledMesh, vertexBuffer, indexBuffer);
		} else if (indexBuffer != null) {
			SectionMesh.SectionDraw draw = compiledMesh.getSectionDraw(layer);
			coalescer.stageTranslucentIndexUpload(
				self,
				node,
				compiledMesh,
				indexBuffer,
				draw != null ? draw.indexCount() : 0,
				draw != null ? draw.indexType() : null
			);
		}
		} finally {
			com.butter.metrics.ButterMetrics.getInstance().phaseEnd(com.butter.metrics.FramePhase.RENDER_TERRAIN_STAGE, stageStart);
		}
		// Staging copies the buffers, so this "allocation" always succeeds; vanilla's
		// uber-buffers never receive the data.
		cir.setReturnValue(true);
	}

	@Inject(method = "setSectionMesh", at = @At("HEAD"))
	private void butter$onSetSectionMesh(SectionMesh newMesh, CallbackInfoReturnable<SectionMesh> cir) {
		com.butter.opt.translucency.TranslucentResortGate.noteMesh();
		try {
			// Meshes with draws reach Butter layer by layer; a mesh with nothing to draw never
			// does, so clear the section's old geometry explicitly.
			VulkanChunkUploadCoalescer coalescer = VulkanChunkUploadCoalescer.getInstance();
			if (butter$handedOver && coalescer.isEnabled() && (newMesh == null || !newMesh.hasRenderableLayers())) {
				butter$handedOver = false;
				coalescer.stageSubchunkRemoval(sectionNode);
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] RenderSection mesh swap staging failed.", t);
		}
	}

	@Inject(method = "setSectionMesh", at = @At("RETURN"))
	private void butter$noteBlockEntities(SectionMesh newMesh, CallbackInfoReturnable<SectionMesh> cir) {
		com.butter.opt.visibility.BlockEntitySections.onMeshSwapped(cir.getReturnValue(), newMesh);
	}

	@Inject(method = "setSectionMesh", at = @At("RETURN"))
	private void butter$noteTerrainReplaced(SectionMesh newMesh, CallbackInfoReturnable<SectionMesh> cir) {
		SectionMesh old = cir.getReturnValue();
		if (old != null && old.hasRenderableLayers()) {
			com.butter.opt.visibility.occlusion.HiZOcclusion.getInstance().onTerrainReplaced(
				net.minecraft.core.SectionPos.x(sectionNode), net.minecraft.core.SectionPos.y(sectionNode), net.minecraft.core.SectionPos.z(sectionNode));
		}
	}

	@Inject(method = "reset", at = @At("RETURN"))
	private void butter$noteBlockEntitiesReset(CallbackInfo ci) {
		com.butter.opt.visibility.BlockEntitySections.onMeshReset();
	}

	@Inject(method = "reset", at = @At("HEAD"))
	private void butter$onResetHead(CallbackInfo ci) {
		try {
			long node = sectionNode;
			AsyncTranslucencySorter.getInstance().invalidateSection(node);
			SmartTextureAnimationController.getInstance().removeSection(node);
			VulkanChunkUploadCoalescer coalescer = VulkanChunkUploadCoalescer.getInstance();
			if (butter$handedOver && coalescer.isEnabled()) {
				butter$handedOver = false;
				coalescer.stageSubchunkRemoval(node);
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] RenderSection reset cleanup failed.", t);
		}
	}
}
