package com.butter.api.vulkan;

/**
 * Immutable description of a single attribute within a Vulkan vertex buffer layout.
 */
public record VertexAttribute(
	String name,
	int location,
	int componentCount,
	int byteSize,
	int byteOffset,
	boolean normalized,
	boolean integerAttribute
) {
}
