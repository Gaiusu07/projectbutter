package com.butter.api.vulkan;

/**
 * Vertex layout modes supported by Butter's Vulkan geometry pipeline.
 */
public enum VertexLayoutMode {
	/**
	 * Minimal 28-byte compact layout used when no shader backend is active for maximum throughput.
	 */
	COMPACT,

	/**
	 * Extended shader layout reserving space for normal, tangent, material ID, and mid-texture UVs.
	 */
	EXTENDED_SHADER
}
