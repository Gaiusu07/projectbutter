package com.butter.api.vulkan;

/**
 * Discrete client rendering phases exposed to external Vulkan shader listeners.
 */
public enum RenderPhase {
	SHADOW_PASS,
	TERRAIN_SOLID,
	TERRAIN_CUTOUT,
	ENTITIES,
	BLOCK_ENTITIES,
	TERRAIN_TRANSLUCENT,
	POST_PROCESS
}
