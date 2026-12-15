package com.butter.api.vulkan;

/**
 * SPI contract describing vertex layouts for chunk and entity geometry in COMPACT and EXTENDED_SHADER modes.
 */
public interface VulkanVertexFormatProvider {
	/**
	 * Returns the currently active layout mode (COMPACT by default when no shader pack is active).
	 */
	VertexLayoutMode getActiveLayoutMode();

	/**
	 * Returns the active vertex layout descriptor for chunk terrain geometry.
	 */
	VertexLayoutDescriptor getChunkVertexLayout();

	/**
	 * Returns the active vertex layout descriptor for entity and block-entity geometry.
	 */
	VertexLayoutDescriptor getEntityVertexLayout();

	/**
	 * Returns the descriptor for an explicit domain and layout mode pair.
	 */
	VertexLayoutDescriptor getLayout(VertexLayoutDescriptor.GeometryDomain domain, VertexLayoutMode mode);

	/**
	 * Callback interface used when populating extended shader attributes per vertex.
	 */
	interface ExtendedVertexWriter {
		void writeNormal(float x, float y, float z);

		void writeTangent(float x, float y, float z, float w);

		void writeMaterialId(int materialId);

		void writeMidTexCoord(float midU, float midV);
	}
}
