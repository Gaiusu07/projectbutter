package com.butter.api.vulkan;

import net.minecraft.world.level.block.state.BlockState;

/**
 * Maps block states to the material IDs a shader pack expects (the {@code mc_Entity.x} of
 * {@code block.properties} in common packs). While one is registered, Butter records an ID for every
 * terrain quad it meshes and hands them to {@link SectionGeometryListener}s with each upload.
 *
 * <p>Called on chunk-meshing worker threads, many times per section: it must be thread-safe and
 * cheap (a lookup in a precomputed table).
 */
@FunctionalInterface
public interface BlockMaterialIdProvider {
	/** The material ID for {@code state}; return {@code -1} (or any value the pack treats as "none") for unmapped blocks. */
	int materialId(BlockState state);
}
