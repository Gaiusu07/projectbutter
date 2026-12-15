package com.butter.opt.chunk.mesh;

import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

import java.util.Map;

/**
 * Carries {@link QuadFacingSorter.Groups} per layer from {@code SectionCompiler.Results} (worker)
 * to {@code CompiledSectionMesh} and on to the upload. Implemented by mixins on both classes.
 */
public interface FacingGroupsHolder {
	/** Never null; mutable on the results, read-only use afterwards. */
	Map<ChunkSectionLayer, QuadFacingSorter.Groups> butter$facingGroups();

	/** Per-quad material IDs by layer (see {@code BlockMaterialIdProvider}); never null, often empty. */
	Map<ChunkSectionLayer, int[]> butter$materialIds();

	/** Bit per layer ordinal: that layer's mesh was converted to compact vertices on the worker. */
	int butter$compactLayerMask();

	void butter$setCompactLayerMask(int mask);

	/** Packed geometry box (see {@code SectionGeometryBounds}); 0 when unknown. */
	long butter$geometryBounds();

	void butter$setGeometryBounds(long bounds);

	/** Detail level the mesh was built at: 0 full, 1 simplified (distant). */
	int butter$lodLevel();

	void butter$setLodLevel(int level);

	static int lodLevel(Object holder) {
		return holder instanceof FacingGroupsHolder h ? h.butter$lodLevel() : -1;
	}

	static long geometryBounds(Object holder) {
		return holder instanceof FacingGroupsHolder h ? h.butter$geometryBounds() : 0L;
	}

	static boolean isCompact(Object holder, ChunkSectionLayer layer) {
		return holder instanceof FacingGroupsHolder h && layer != null && (h.butter$compactLayerMask() & (1 << layer.ordinal())) != 0;
	}

	static int[] materialIds(Object holder, ChunkSectionLayer layer) {
		if (holder instanceof FacingGroupsHolder h && layer != null) {
			Map<ChunkSectionLayer, int[]> m = h.butter$materialIds();
			return m != null ? m.get(layer) : null;
		}
		return null;
	}

	static QuadFacingSorter.Groups get(Object holder, ChunkSectionLayer layer) {
		if (holder instanceof FacingGroupsHolder h && layer != null) {
			Map<ChunkSectionLayer, QuadFacingSorter.Groups> m = h.butter$facingGroups();
			return m != null ? m.get(layer) : null;
		}
		return null;
	}
}
