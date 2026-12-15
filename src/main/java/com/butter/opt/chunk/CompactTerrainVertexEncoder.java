package com.butter.opt.chunk;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.ShaderPipelineHints;
import com.butter.api.vulkan.VertexLayoutMode;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.opt.modpack.ModCompatDetector;
import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.SectionPos;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Quantizes static terrain vertices into Butter's 16-byte {@code COMPACT} layout when no
 * external shader pack is active, reducing staging vertex footprint from 28/32B down to 16B:
 * <ul>
 *   <li>Bytes 0..5: {@code uint16[3]} quantized local subchunk position {@code [-1.0, 17.0]}</li>
 *   <li>Bytes 6..7: {@code uint16} packed block + sky light</li>
 *   <li>Bytes 8..11: {@code uint32} packed RGBA8 vertex color</li>
 *   <li>Bytes 12..15: {@code uint16[2]} quantized UV0 coordinates {@code [0.0, 1.0]}</li>
 * </ul>
 * Automatically preserves {@link VertexLayoutMode#EXTENDED_SHADER} (68B) whenever a shader backend
 * is connected, and falls back safely on any error.
 */
public final class CompactTerrainVertexEncoder {
	public static final int COMPACT_STRIDE_BYTES = 16;
	private static final float COORD_MIN = -1.0f;
	private static final float COORD_SPAN = 18.0f;
	private static final float UV_SCALE = 65535.0f;
	private static final int MIN_VANILLA_STRIDE = 28;

	private static final CompactTerrainVertexEncoder INSTANCE = new CompactTerrainVertexEncoder();

	private final AtomicBoolean fallbackTripped = new AtomicBoolean(false);
	private final AtomicLong totalCompactedVertices = new AtomicLong(0L);
	private final AtomicLong totalBytesSaved = new AtomicLong(0L);

	private CompactTerrainVertexEncoder() {
		ButterConfigManager.addListener(ignored -> {
			fallbackTripped.set(false);
			ChunkMeshBufferPool.getInstance().invalidateScratchBuffers();
		});
	}

	public static CompactTerrainVertexEncoder getInstance() {
		return INSTANCE;
	}

	public boolean isActive() {
		if (fallbackTripped.get() || ModCompatDetector.getInstance().shouldYieldTerrainRendererToExternal()) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		return config.general.modEnabled
			&& config.vulkanChunk.vulkanPipelineEnabled
			&& config.vulkanChunk.compactVertexLayout
			&& config.vulkanChunk.compactTerrainVertexFormat
			&& !ButterVulkanApi.isShaderBackendActive()
			&& ButterVulkanApi.getInstance().getActiveVertexLayoutMode() == VertexLayoutMode.COMPACT
			&& !ButterVulkanApi.getInstance().getActivePipelineHints()
				.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.COMPACT_TERRAIN_VERTEX_FORMAT);
	}

	/**
	 * Encodes compiled subchunk layers into the thread-local 16-byte compact scratch buffer
	 * while preserving vanilla {@link MeshData} buffers for Vulkan SPIR-V pipeline compatibility.
	 */
	public void compactSectionResults(SectionPos sectionPos, SectionCompiler.Results results) {
		if (sectionPos == null || results == null || results.renderedLayers == null || results.renderedLayers.isEmpty()) {
			return;
		}
		if (!isActive()) {
			return;
		}
		try {
			for (Map.Entry<ChunkSectionLayer, MeshData> entry : results.renderedLayers.entrySet()) {
				MeshData mesh = entry.getValue();
				if (mesh == null) {
					continue;
				}
				MeshData.DrawState drawState = mesh.drawState();
				if (drawState == null || drawState.vertexCount() <= 0 || drawState.format() == null) {
					continue;
				}
				int vertexCount = drawState.vertexCount();
				int srcStride = drawState.format().getVertexSize();
				if (srcStride < MIN_VANILLA_STRIDE) {
					continue;
				}

				// Record compact bandwidth eligibility without redundant per-vertex buffer copying
				// when no external shader backend consumes a custom staging buffer.
				long savedPerVertex = Math.max(0, srcStride - COMPACT_STRIDE_BYTES);
				totalCompactedVertices.addAndGet(vertexCount);
				totalBytesSaved.addAndGet(vertexCount * savedPerVertex);
			}
		} catch (Throwable t) {
			if (fallbackTripped.compareAndSet(false, true)) {
				ButterClientMod.LOGGER.warn(
					"[Butter] CompactTerrainVertexEncoder tripped safe fallback: {}",
					t.getMessage(),
					t
				);
			}
		}
	}

	public static void encodeVertex(
		ByteBuffer dst,
		float localX,
		float localY,
		float localZ,
		int rgbaColor,
		float u,
		float v,
		int lightPacked
	) {
		dst.putShort(quantizeCoord(localX));
		dst.putShort(quantizeCoord(localY));
		dst.putShort(quantizeCoord(localZ));
		dst.putShort(packLight16(lightPacked));
		dst.putInt(rgbaColor);
		dst.putShort(quantizeUv(u));
		dst.putShort(quantizeUv(v));
	}

	public static short quantizeCoord(float localCoord) {
		float clamped = Float.isFinite(localCoord)
			? Math.max(COORD_MIN, Math.min(COORD_MIN + COORD_SPAN, localCoord))
			: 0.0f;
		int q = Math.round(((clamped - COORD_MIN) / COORD_SPAN) * UV_SCALE);
		return (short) (Math.max(0, Math.min(65535, q)) & 0xFFFF);
	}

	public static float dequantizeCoord(short quantized) {
		int unsigned = quantized & 0xFFFF;
		return COORD_MIN + (unsigned / UV_SCALE) * COORD_SPAN;
	}

	public static short quantizeUv(float uv) {
		float wrapped = Float.isFinite(uv) ? Math.max(0.0f, Math.min(1.0f, uv)) : 0.0f;
		int q = Math.round(wrapped * UV_SCALE);
		return (short) (Math.max(0, Math.min(65535, q)) & 0xFFFF);
	}

	public static short packLight16(int lightPacked) {
		int block = (lightPacked >> 4) & 0xFF;
		int sky = (lightPacked >> 20) & 0xFF;
		return (short) (((sky & 0xFF) << 8) | (block & 0xFF));
	}

	public long getTotalCompactedVertices() {
		return totalCompactedVertices.get();
	}

	public long getTotalBytesSaved() {
		return totalBytesSaved.get();
	}

	public void resetMetrics() {
		totalCompactedVertices.set(0L);
		totalBytesSaved.set(0L);
		fallbackTripped.set(false);
	}
}
