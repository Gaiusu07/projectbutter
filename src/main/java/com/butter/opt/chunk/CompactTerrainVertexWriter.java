package com.butter.opt.chunk;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.ShaderPipelineHints;
import com.butter.api.vulkan.VertexLayoutMode;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.metrics.ButterDiagnostics;
import com.butter.opt.chunk.vertex.ButterVertexFormat;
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
 * Generates compact (16-byte) or extended shader (68-byte) terrain vertex buffers directly
 * into {@link ChunkMeshBufferPool} scratch slots from compiled subchunk geometry, reducing
 * staging VRAM/upload bandwidth when no shader backend is active while preserving full shader
 * attributes when {@link ButterVulkanApi#isShaderBackendActive()} is {@code true}.
 */
public final class CompactTerrainVertexWriter {
	public static final int COMPACT_STRIDE_BYTES = 16;
	public static final int EXTENDED_STRIDE_BYTES = 68;
	private static final int MIN_VANILLA_STRIDE = 28;

	private static final CompactTerrainVertexWriter INSTANCE = new CompactTerrainVertexWriter();

	private final AtomicBoolean fallbackTripped = new AtomicBoolean(false);
	private final AtomicLong totalCompactVerticesWritten = new AtomicLong(0L);
	private final AtomicLong totalExtendedVerticesWritten = new AtomicLong(0L);
	private final AtomicLong totalBytesSaved = new AtomicLong(0L);

	private CompactTerrainVertexWriter() {
		ButterConfigManager.addListener(ignored -> fallbackTripped.set(false));
	}

	public static CompactTerrainVertexWriter getInstance() {
		return INSTANCE;
	}

	public boolean isEnabled() {
		if (fallbackTripped.get() || ModCompatDetector.getInstance().shouldYieldTerrainRendererToExternal()) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		return config.general.modEnabled
			&& config.vulkanChunk.vulkanPipelineEnabled
			&& config.vulkanChunk.compactTerrainMesher;
	}

	/**
	 * Writes compiled subchunk terrain vertices into {@link ChunkMeshBufferPool} using
	 * either {@link VertexLayoutMode#COMPACT} (16B quantized) or
	 * {@link VertexLayoutMode#EXTENDED_SHADER} (68B with normals, tangents, material ID,
	 * and quad center {@code mc_midTexCoord}).
	 */
	public void writeSectionMeshes(SectionPos sectionPos, SectionCompiler.Results results) {
		if (!isEnabled() || sectionPos == null || results == null
			|| results.renderedLayers == null || results.renderedLayers.isEmpty()) {
			return;
		}
		try {
			ButterVulkanApi vulkanApi = ButterVulkanApi.getInstance();
			boolean shaderActive = ButterVulkanApi.isShaderBackendActive()
				|| vulkanApi.getActiveVertexLayoutMode() == VertexLayoutMode.EXTENDED_SHADER;

			if (!shaderActive) {
				ShaderPipelineHints hints = vulkanApi.getActivePipelineHints();
				ButterConfig cfg = ButterConfigManager.get();
				if (hints.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.COMPACT_TERRAIN_VERTEX_FORMAT)
					|| !cfg.vulkanChunk.compactVertexLayout
					|| !cfg.vulkanChunk.compactTerrainVertexFormat) {
					return;
				}
			}

			int materialSeed = computeSectionMaterialId(sectionPos);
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

				ByteBuffer rawSrc = mesh.vertexBuffer();
				if (rawSrc == null) {
					continue;
				}
				ByteBuffer src = rawSrc.duplicate().order(ByteOrder.LITTLE_ENDIAN);
				int startPos = src.position();
				if (src.remaining() < vertexCount * srcStride) {
					continue;
				}

				ByteBuffer dst = ChunkMeshBufferPool.getInstance().acquireScratchBuffer(vertexCount);
				if (!shaderActive) {
					if (ButterVertexFormat.isQuantizedCompactActive()
						&& dst != null
						&& dst.capacity() >= vertexCount * COMPACT_STRIDE_BYTES) {
						writeCompactVertices(src, startPos, srcStride, vertexCount, dst);
						totalCompactVerticesWritten.addAndGet(vertexCount);
						totalBytesSaved.addAndGet(vertexCount * (long) Math.max(0, srcStride - COMPACT_STRIDE_BYTES));
						ButterDiagnostics.getInstance().recordCompactVerticesWritten(vertexCount);
					}
					continue;
				}

				if (dst == null || dst.capacity() < vertexCount * EXTENDED_STRIDE_BYTES) {
					continue;
				}

				writeExtendedShaderVertices(src, startPos, srcStride, vertexCount, materialSeed, dst);
				totalExtendedVerticesWritten.addAndGet(vertexCount);
			}
		} catch (Throwable t) {
			tripFallback("writeSectionMeshes", t);
		}
	}

	private static void writeCompactVertices(
		ByteBuffer src,
		int startPos,
		int srcStride,
		int vertexCount,
		ByteBuffer dst
	) {
		for (int i = 0; i < vertexCount; i++) {
			int base = startPos + i * srcStride;
			float lx = src.getFloat(base);
			float ly = src.getFloat(base + 4);
			float lz = src.getFloat(base + 8);
			int color = src.getInt(base + 12);
			float u = src.getFloat(base + 16);
			float v = src.getFloat(base + 20);
			int light = src.getInt(base + 24);
			CompactTerrainVertexEncoder.encodeVertex(dst, lx, ly, lz, color, u, v, light);
		}
	}

	private static void writeExtendedShaderVertices(
		ByteBuffer src,
		int startPos,
		int srcStride,
		int vertexCount,
		int sectionMaterialId,
		ByteBuffer dst
	) {
		int quadCount = vertexCount / 4;
		for (int q = 0; q < quadCount; q++) {
			int qVertStart = q * 4;
			int b0 = startPos + qVertStart * srcStride;
			int b1 = startPos + (qVertStart + 1) * srcStride;
			int b2 = startPos + (qVertStart + 2) * srcStride;

			float x0 = src.getFloat(b0);
			float y0 = src.getFloat(b0 + 4);
			float z0 = src.getFloat(b0 + 8);
			float u0 = src.getFloat(b0 + 16);
			float v0 = src.getFloat(b0 + 20);

			float x1 = src.getFloat(b1);
			float y1 = src.getFloat(b1 + 4);
			float z1 = src.getFloat(b1 + 8);
			float u1 = src.getFloat(b1 + 16);
			float v1 = src.getFloat(b1 + 20);

			float x2 = src.getFloat(b2);
			float y2 = src.getFloat(b2 + 4);
			float z2 = src.getFloat(b2 + 8);
			float u2 = src.getFloat(b2 + 16);
			float v2 = src.getFloat(b2 + 20);

			int b3 = startPos + (qVertStart + 3) * srcStride;
			float u3 = src.getFloat(b3 + 16);
			float v3 = src.getFloat(b3 + 20);

			float midU = (u0 + u1 + u2 + u3) * 0.25f;
			float midV = (v0 + v1 + v2 + v3) * 0.25f;

			// Compute face normal and tangent from quad edges (zero heap allocations).
			float e1x = x1 - x0;
			float e1y = y1 - y0;
			float e1z = z1 - z0;
			float e2x = x2 - x0;
			float e2y = y2 - y0;
			float e2z = z2 - z0;

			float nx = e1y * e2z - e1z * e2y;
			float ny = e1z * e2x - e1x * e2z;
			float nz = e1x * e2y - e1y * e2x;
			float nLen = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
			if (nLen > 1.0e-5f) {
				float inv = 1.0f / nLen;
				nx *= inv;
				ny *= inv;
				nz *= inv;
			} else {
				nx = 0.0f;
				ny = 1.0f;
				nz = 0.0f;
			}

			float tx = e1x;
			float ty = e1y;
			float tz = e1z;
			float tLen = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
			if (tLen > 1.0e-5f) {
				float inv = 1.0f / tLen;
				tx *= inv;
				ty *= inv;
				tz *= inv;
			} else {
				tx = 1.0f;
				ty = 0.0f;
				tz = 0.0f;
			}

			for (int k = 0; k < 4; k++) {
				int base = startPos + (qVertStart + k) * srcStride;
				float lx = src.getFloat(base);
				float ly = src.getFloat(base + 4);
				float lz = src.getFloat(base + 8);
				int color = src.getInt(base + 12);
				float u = src.getFloat(base + 16);
				float v = src.getFloat(base + 20);
				int light = src.getInt(base + 24);

				// 68B layout matching DefaultVulkanVertexFormatProvider#createExtendedLayout
				dst.putFloat(lx);
				dst.putFloat(ly);
				dst.putFloat(lz);
				dst.putInt(color);
				dst.putFloat(u);
				dst.putFloat(v);
				dst.putInt(light);
				dst.putFloat(nx);
				dst.putFloat(ny);
				dst.putFloat(nz);
				dst.putFloat(tx);
				dst.putFloat(ty);
				dst.putFloat(tz);
				dst.putFloat(1.0f);
				dst.putInt(sectionMaterialId);
				dst.putFloat(midU);
				dst.putFloat(midV);
			}
		}

		// Write any trailing non-quad vertices safely.
		for (int i = quadCount * 4; i < vertexCount; i++) {
			int base = startPos + i * srcStride;
			float lx = src.getFloat(base);
			float ly = src.getFloat(base + 4);
			float lz = src.getFloat(base + 8);
			int color = src.getInt(base + 12);
			float u = src.getFloat(base + 16);
			float v = src.getFloat(base + 20);
			int light = src.getInt(base + 24);

			dst.putFloat(lx);
			dst.putFloat(ly);
			dst.putFloat(lz);
			dst.putInt(color);
			dst.putFloat(u);
			dst.putFloat(v);
			dst.putInt(light);
			dst.putFloat(0.0f);
			dst.putFloat(1.0f);
			dst.putFloat(0.0f);
			dst.putFloat(1.0f);
			dst.putFloat(0.0f);
			dst.putFloat(0.0f);
			dst.putFloat(1.0f);
			dst.putInt(sectionMaterialId);
			dst.putFloat(u);
			dst.putFloat(v);
		}
	}

	private static int computeSectionMaterialId(SectionPos pos) {
		return (pos.getX() & 0x3FF) | ((pos.getY() & 0xFF) << 10) | ((pos.getZ() & 0x3FF) << 18);
	}

	public void tripFallback(String stage, Throwable error) {
		if (fallbackTripped.compareAndSet(false, true)) {
			com.butter.metrics.ButterDiagnostics.getInstance().recordFallback();
			ButterClientMod.LOGGER.warn(
				"[Butter] CompactTerrainVertexWriter tripped safe vanilla fallback at {}: {}",
				stage,
				error != null ? error.getMessage() : "unknown error",
				error
			);
		}
	}

	public void reset() {
		fallbackTripped.set(false);
	}

	public long getTotalCompactVerticesWritten() {
		return totalCompactVerticesWritten.get();
	}

	public long getTotalExtendedVerticesWritten() {
		return totalExtendedVerticesWritten.get();
	}

	public long getTotalBytesSaved() {
		return totalBytesSaved.get();
	}
}
