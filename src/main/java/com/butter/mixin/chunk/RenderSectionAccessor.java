package com.butter.mixin.chunk;

import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.nio.ByteBuffer;

/**
 * Exposes {@link SectionRenderDispatcher.RenderSection} upload entry points.
 *
 * <p>{@code addSectionBuffersToUberBuffer} lets {@link com.butter.opt.translucency.AsyncTranslucencySorter}
 * push sorted translucent indices through the normal upload path. The two upload callbacks are
 * what vanilla runs once a buffer reaches the GPU (they flag the layer uploaded and swap the mesh
 * in when complete); Butter runs them itself after flushing a section into its region arenas,
 * since it owns terrain uploads and vanilla's uber-buffers never see the data.
 */
@Mixin(SectionRenderDispatcher.RenderSection.class)
public interface RenderSectionAccessor {
	@Invoker("addSectionBuffersToUberBuffer")
	boolean butter$addSectionBuffersToUberBuffer(
		ChunkSectionLayer layer,
		CompiledSectionMesh compiledMesh,
		ByteBuffer vertexBuffer,
		ByteBuffer indexBuffer
	);

	@Invoker("vertexBufferUploadCallback")
	void butter$vertexBufferUploadCallback(CompiledSectionMesh compiledMesh, ChunkSectionLayer layer);

	@Invoker("indexBufferUploadCallback")
	void butter$indexBufferUploadCallback(CompiledSectionMesh compiledMesh, ChunkSectionLayer layer, boolean indexOnly);
}
