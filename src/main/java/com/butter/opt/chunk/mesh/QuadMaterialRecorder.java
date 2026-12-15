package com.butter.opt.chunk.mesh;

import com.butter.api.vulkan.BlockMaterialIdProvider;
import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.mixin.chunk.BufferBuilderVertexCountAccessor;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Records one material ID per quad while Butter meshes a section, for shader backends. Rather than
 * wrapping every output path (static models, FRAPI, custom renderers, fluids), it watches each layer
 * builder's vertex count: quads added since the previous block belong to that block.
 */
public final class QuadMaterialRecorder {
	private static final ThreadLocal<QuadMaterialRecorder> LOCAL = ThreadLocal.withInitial(QuadMaterialRecorder::new);
	private static final int LAYERS = ChunkSectionLayer.values().length;

	private final IntArrayList[] ids = new IntArrayList[LAYERS];
	private final int[] seenVertices = new int[LAYERS];
	private BlockMaterialIdProvider provider;
	private int currentId;

	private QuadMaterialRecorder() {
		for (int i = 0; i < LAYERS; i++) {
			ids[i] = new IntArrayList();
		}
	}

	/** A recorder for this thread's section, or {@code null} when no provider is registered. */
	public static QuadMaterialRecorder beginIfActive() {
		BlockMaterialIdProvider provider = ButterVulkanApi.getInstance().getBlockMaterialIdProvider();
		if (provider == null) {
			return null;
		}
		QuadMaterialRecorder rec = LOCAL.get();
		rec.provider = provider;
		rec.currentId = -1;
		for (int i = 0; i < LAYERS; i++) {
			rec.ids[i].clear();
			rec.seenVertices[i] = 0;
		}
		return rec;
	}

	/** Call before meshing each block: assigns the previous block's ID to the quads it produced. */
	public void mark(BufferBuilder[] builders, BlockState next) {
		flush(builders);
		int id;
		try {
			id = provider.materialId(next);
		} catch (Throwable t) {
			id = -1;
		}
		currentId = id;
	}

	/** Call after the last block, before the builders are built. */
	public void finish(BufferBuilder[] builders) {
		flush(builders);
	}

	private void flush(BufferBuilder[] builders) {
		for (int i = 0; i < LAYERS && i < builders.length; i++) {
			BufferBuilder b = builders[i];
			if (b == null) {
				continue;
			}
			int vertices = ((BufferBuilderVertexCountAccessor) b).butter$getVertices();
			int added = vertices - seenVertices[i];
			if (added <= 0) {
				continue;
			}
			seenVertices[i] = vertices;
			IntArrayList list = ids[i];
			for (int q = added >> 2; q > 0; q--) {
				list.add(currentId);
			}
		}
	}

	/** Stores the IDs of {@code layer} on the results, if they line up with the built mesh. */
	public void attach(SectionCompiler.Results results, ChunkSectionLayer layer, MeshData mesh) {
		IntArrayList list = ids[layer.ordinal()];
		if (mesh == null || list.isEmpty() || !((Object) results instanceof FacingGroupsHolder holder)) {
			return;
		}
		if (list.size() * 4 != mesh.drawState().vertexCount()) {
			return; // a renderer wrote partial quads; IDs would be misaligned
		}
		try {
			holder.butter$materialIds().put(layer, list.toIntArray());
		} catch (RuntimeException ignored) {
			// holder without a mutable map (constructed outside the mixin's initializer): skip IDs
		}
	}
}
