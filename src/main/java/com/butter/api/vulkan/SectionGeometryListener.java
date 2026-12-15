package com.butter.api.vulkan;

import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

/**
 * Follows where Butter keeps each section's terrain geometry, so a shader backend can keep its
 * own per-vertex data (material IDs, tangents, mid-texture UVs) in a buffer laid out like Butter's
 * region vertex buffer and bind it as an extra vertex buffer in its pipelines.
 *
 * <p>Vertices of a section layer live at {@code [baseVertex, baseVertex + vertexCount)} of its
 * region's vertex buffer, four per quad, quad {@code q} at {@code baseVertex + 4q}. All callbacks
 * run on the render thread, before the frame that first draws the change.
 */
public interface SectionGeometryListener {
	/**
	 * A section layer received new geometry.
	 *
	 * @param regionKey       the region whose vertex buffer holds it
	 * @param quadMaterialIds one ID per quad in draw order, or {@code null} when no
	 *                        {@link BlockMaterialIdProvider} was registered or the section was
	 *                        meshed by vanilla's compiler
	 */
	void onSectionLayerUploaded(
		long sectionNode,
		ChunkSectionLayer layer,
		long regionKey,
		int baseVertex,
		int vertexCount,
		int[] quadMaterialIds
	);

	/** A section layer's geometry was moved inside its region's buffer (defragmentation); contents are unchanged. */
	default void onSectionLayerMoved(long sectionNode, ChunkSectionLayer layer, long regionKey, int newBaseVertex) {
	}

	/** Every layer of the section was dropped. */
	default void onSectionRemoved(long sectionNode) {
	}

	/** Butter dropped all terrain geometry (world change, resource reload); everything will be re-uploaded. */
	default void onAllSectionsCleared() {
	}
}
