package com.butter.opt.chunk.vertex;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.ShaderPipelineHints;
import com.butter.api.vulkan.VertexLayoutMode;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;

/**
 * Authoritative facade resolving Butter's active chunk vertex layout:
 * <ul>
 *   <li>{@code COMPACT 16B}: quantized local coordinates, packed light/color, and UV0 when no external shader backend is active</li>
 *   <li>{@code STD 28B}: standard fallback when compact vertex layout is disabled</li>
 *   <li>{@code SHADER 68B}: full {@link VertexLayoutMode#EXTENDED_SHADER} layout with normals, tangents, material ID, and {@code mc_midTexCoord}</li>
 * </ul>
 */
public final class ButterVertexFormat {
	public static final int COMPACT_STRIDE_BYTES = 16;
	public static final int STANDARD_STRIDE_BYTES = 28;
	public static final int EXTENDED_SHADER_STRIDE_BYTES = 68;

	private ButterVertexFormat() {
	}

	public static VertexLayoutMode resolveActiveMode() {
		ButterVulkanApi api = ButterVulkanApi.getInstance();
		if (ButterVulkanApi.isShaderBackendActive()
			|| api.getActiveVertexLayoutMode() == VertexLayoutMode.EXTENDED_SHADER) {
			return VertexLayoutMode.EXTENDED_SHADER;
		}
		return VertexLayoutMode.COMPACT;
	}

	public static boolean isQuantizedCompactActive() {
		if (resolveActiveMode() == VertexLayoutMode.EXTENDED_SHADER) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled
			|| !config.vulkanChunk.compactVertexLayout
			|| !config.vulkanChunk.compactTerrainVertexFormat) {
			return false;
		}
		return !ButterVulkanApi.getInstance()
			.getActivePipelineHints()
			.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.COMPACT_TERRAIN_VERTEX_FORMAT);
	}

	public static int resolveActiveStrideBytes() {
		if (resolveActiveMode() == VertexLayoutMode.EXTENDED_SHADER) {
			return EXTENDED_SHADER_STRIDE_BYTES;
		}
		return isQuantizedCompactActive() ? COMPACT_STRIDE_BYTES : STANDARD_STRIDE_BYTES;
	}

	public static String getActiveModeLabel() {
		if (resolveActiveMode() == VertexLayoutMode.EXTENDED_SHADER) {
			return "SHADER 68B";
		}
		return isQuantizedCompactActive() ? "COMPACT 16B" : "STD 28B";
	}
}
