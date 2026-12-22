package com.butter.opt.chunk.vertex;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.ShaderPipelineHints;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.metrics.ButterDiagnostics;
import com.butter.opt.chunk.mesh.FacingGroupsHolder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

/**
 * Butter's 20-byte terrain vertex, laid out like Sodium's compact chunk vertex, replacing vanilla's
 * 28-byte {@link DefaultVertexFormat#BLOCK} in Butter's region buffers.
 *
 * <pre>
 *  0  Position  RG32_UINT   x, y, z as 20-bit fixed point over [-8, 24) blocks from the section
 *                           origin (1/32768 block), split into high and low 10-bit halves
 *  8  Color     RGBA8_UNORM copied as is
 * 12  UV0       RG16_UINT   atlas coordinates in 1/65536, rounded toward the quad's UV centre so a
 *                           face never samples past its own sprite
 * 16  UV2       RGBA8_UINT  block light, sky light (vanilla's 0..240 values), two spare bytes
 * </pre>
 *
 * Meshes are converted on the chunk build workers, in place inside the mesh's own buffer (the
 * output is smaller, so it never overtakes the input), right after the last reader of the original
 * bytes. Uploads then copy the compact prefix. A mesh that missed the worker step is converted at
 * upload, and one converted under a mode that has since been switched off is expanded back.
 */
public final class CompactTerrainCodec {
	public static final int STRIDE = 20;
	public static final VertexFormat FORMAT = VertexFormat.builder(0)
		.addAttribute("Position", GpuFormat.RG32_UINT)
		.addAttribute("Color", GpuFormat.RGBA8_UNORM)
		.addAttribute("UV0", GpuFormat.RG16_UINT)
		.addAttribute("UV2", GpuFormat.RGBA8_UINT)
		.build();

	private static final VertexFormat SOURCE = DefaultVertexFormat.BLOCK;
	private static final int SRC_STRIDE = SOURCE.getVertexSize();
	private static final int SRC_POS = SOURCE.getElement("Position").offset();
	private static final int SRC_COLOR = SOURCE.getElement("Color").offset();
	private static final int SRC_UV0 = SOURCE.getElement("UV0").offset();
	private static final int SRC_UV2 = SOURCE.getElement("UV2").offset();

	private static final float POS_ORIGIN = 8.0f;
	private static final float POS_SCALE = 32768.0f;
	private static final int POS_MAX = (1 << 20) - 1;
	private static final float UV_SCALE = 65536.0f;
	private static final int UV_MAX = 0xFFFF;

	private static volatile boolean active = false;
	private static final AtomicBoolean TRIPPED = new AtomicBoolean(false);

	public static final LongAdder WORKER_VERTICES = new LongAdder();
	public static final LongAdder UPLOAD_ENCODED_VERTICES = new LongAdder();
	public static final LongAdder DECODED_VERTICES = new LongAdder();
	public static final LongAdder CLAMPED_VERTICES = new LongAdder();
	public static final LongAdder UPLOADED_BYTES = new LongAdder();
	public static final LongAdder SAVED_BYTES = new LongAdder();

	static {
		if (FORMAT.getVertexSize() != STRIDE || SRC_STRIDE != 28) {
			throw new IllegalStateException("Unexpected terrain vertex layout: compact " + FORMAT.getVertexSize() + ", vanilla " + SRC_STRIDE);
		}
		ButterConfigManager.addListener(ignored -> TRIPPED.set(false));
	}

	private CompactTerrainCodec() {
	}

	/** Whether Butter's region buffers currently hold compact vertices. Changed only by the region manager. */
	public static boolean isActive() {
		return active;
	}

	/** Set by the region manager, together with a rebuild of every section. */
	public static void setActive(boolean value) {
		active = value;
	}

	public static int regionStride() {
		return active ? STRIDE : SRC_STRIDE;
	}

	/** Whether the config and the environment allow compact terrain while Butter owns terrain uploads. */
	public static boolean isWanted() {
		if (TRIPPED.get()) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled
			|| !config.vulkanChunk.compactVertexLayout
			|| !config.vulkanChunk.compactTerrainVertexFormat) {
			return false;
		}
		ButterVulkanApi api = ButterVulkanApi.getInstance();
		if (ButterVulkanApi.isShaderBackendActive() || api.hasSectionGeometryListeners()) {
			// Shader backends and geometry listeners read region vertices in vanilla's layout.
			return false;
		}
		return !api.getActivePipelineHints().isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.COMPACT_TERRAIN_VERTEX_FORMAT);
	}

	public static void trip(String stage, Throwable error) {
		if (TRIPPED.compareAndSet(false, true)) {
			ButterClientMod.LOGGER.warn("[Butter] Compact terrain vertices disabled after an error in {}; using vanilla's layout.", stage, error);
			ButterDiagnostics.getInstance().recordFallback();
		}
	}

	/** Totals since launch, in {@link #statsText} order. */
	public static long[] counters() {
		return new long[] {
			WORKER_VERTICES.sum(), UPLOAD_ENCODED_VERTICES.sum(), DECODED_VERTICES.sum(),
			CLAMPED_VERTICES.sum(), UPLOADED_BYTES.sum(), SAVED_BYTES.sum()
		};
	}

	/** One bench line: what changed since {@code start} (from {@link #counters()}). */
	public static String statsText(long[] start) {
		long[] now = counters();
		long[] d = new long[now.length];
		for (int i = 0; i < now.length; i++) {
			d[i] = now[i] - (start != null && i < start.length ? start[i] : 0L);
		}
		String state = active
			? "ativo, " + STRIDE + " B por vértice (vanilla: " + SRC_STRIDE + " B)"
			: (TRIPPED.get() ? "desligado após erro, " : "desligado, ") + SRC_STRIDE + " B por vértice";
		return String.format(java.util.Locale.ROOT,
			"Vértices compactos do terreno -> %s | convertidos nas workers: %d | na thread de render: %d | expandidos de volta: %d | fora da faixa (presos): %d | enviados à GPU: %.1f MB | economizados: %.1f MB%n",
			state, d[0], d[1], d[2], d[3], d[4] / 1048576.0, d[5] / 1048576.0);
	}

	/**
	 * Worker step: converts every layer of freshly compiled results in place and marks them, so the
	 * upload only copies the compact prefix. Runs after the last reader of the original bytes.
	 */
	public static void encodeResults(SectionCompiler.Results results) {
		if (!active || results == null || results.renderedLayers == null || results.renderedLayers.isEmpty()) {
			return;
		}
		if (!((Object) results instanceof FacingGroupsHolder holder)) {
			return;
		}
		try {
			int mask = holder.butter$compactLayerMask(); // set for layers copied from the mesh cache
			for (Map.Entry<ChunkSectionLayer, MeshData> entry : results.renderedLayers.entrySet()) {
				MeshData mesh = entry.getValue();
				if (mesh == null || mesh.drawState().format() != SOURCE || (mask & (1 << entry.getKey().ordinal())) != 0) {
					continue;
				}
				int count = mesh.drawState().vertexCount();
				ByteBuffer buffer = mesh.vertexBuffer();
				if (count <= 0 || (count & 3) != 0 || buffer.remaining() < (long) count * SRC_STRIDE) {
					continue;
				}
				long addr = MemoryUtil.memAddress(buffer);
				encode(addr, addr, count);
				WORKER_VERTICES.add(count);
				mask |= 1 << entry.getKey().ordinal();
				// Marked layer by layer: a converted mesh must never be uploaded as a vanilla one.
				holder.butter$setCompactLayerMask(mask);
			}
		} catch (Throwable t) {
			// Layers converted so far stay marked; the rest upload as vanilla meshes and the trip
			// switches regions back to vanilla's layout with a full rebuild.
			trip("encodeResults", t);
		}
	}

	/**
	 * Builds the native buffer to stage for one uploaded layer. {@code meshCompact} says whether
	 * the worker already converted this mesh. The caller frees the result with {@link MemoryUtil#memFree}.
	 */
	public static ByteBuffer stageCopy(ByteBuffer src, boolean meshCompact) {
		ByteBuffer dup = src.duplicate();
		int bytes = dup.remaining();
		if (bytes <= 0) {
			return null;
		}
		int count = bytes / SRC_STRIDE;
		long srcAddr = MemoryUtil.memAddress(dup);
		if (active) {
			int outBytes = count * STRIDE;
			ByteBuffer dst = MemoryUtil.memAlloc(outBytes);
			long dstAddr = MemoryUtil.memAddress(dst);
			if (meshCompact) {
				MemoryUtil.memCopy(srcAddr, dstAddr, outBytes);
			} else {
				if ((count & 3) != 0) {
					MemoryUtil.memFree(dst);
					throw new IllegalStateException("Terrain mesh is not made of quads: " + count + " vertices");
				}
				encode(srcAddr, dstAddr, count);
				UPLOAD_ENCODED_VERTICES.add(count);
			}
			UPLOADED_BYTES.add(outBytes);
			SAVED_BYTES.add((long) count * (SRC_STRIDE - STRIDE));
			ButterDiagnostics.getInstance().recordCompactVerticesWritten(count);
			return dst;
		}
		ByteBuffer dst = MemoryUtil.memAlloc(count * SRC_STRIDE);
		long dstAddr = MemoryUtil.memAddress(dst);
		if (meshCompact) {
			decode(srcAddr, dstAddr, count);
			DECODED_VERTICES.add(count);
		} else {
			MemoryUtil.memCopy(srcAddr, dstAddr, (long) count * SRC_STRIDE);
		}
		UPLOADED_BYTES.add((long) count * SRC_STRIDE);
		return dst;
	}

	/**
	 * Converts {@code count} vanilla vertices (a multiple of four, in quads) from {@code src} to
	 * {@code dst}. {@code dst} may equal {@code src}: each quad is read whole before it is written,
	 * and the output of quad n ends before the input of quad n + 1 starts.
	 */
	private static void encode(long src, long dst, int count) {
		float[] u = new float[4];
		float[] v = new float[4];
		int[] hi = new int[4];
		int[] lo = new int[4];
		int[] color = new int[4];
		int[] light = new int[4];
		int clamped = 0;
		for (int q = 0; q < count; q += 4) {
			long in = src + (long) q * SRC_STRIDE;
			for (int i = 0; i < 4; i++) {
				long p = in + (long) i * SRC_STRIDE;
				int qx = quantizePosition(MemoryUtil.memGetFloat(p + SRC_POS));
				int qy = quantizePosition(MemoryUtil.memGetFloat(p + SRC_POS + 4));
				int qz = quantizePosition(MemoryUtil.memGetFloat(p + SRC_POS + 8));
				if ((qx | qy | qz) < 0) {
					clamped++;
					qx = clampPosition(qx);
					qy = clampPosition(qy);
					qz = clampPosition(qz);
				}
				hi[i] = ((qx >>> 10) & 1023) | (((qy >>> 10) & 1023) << 10) | (((qz >>> 10) & 1023) << 20);
				lo[i] = (qx & 1023) | ((qy & 1023) << 10) | ((qz & 1023) << 20);
				color[i] = MemoryUtil.memGetInt(p + SRC_COLOR);
				u[i] = MemoryUtil.memGetFloat(p + SRC_UV0);
				v[i] = MemoryUtil.memGetFloat(p + SRC_UV0 + 4);
				int block = clampByte(MemoryUtil.memGetShort(p + SRC_UV2));
				int sky = clampByte(MemoryUtil.memGetShort(p + SRC_UV2 + 2));
				light[i] = block | (sky << 8);
			}
			float cu = (u[0] + u[1] + u[2] + u[3]) * 0.25f;
			float cv = (v[0] + v[1] + v[2] + v[3]) * 0.25f;
			long out = dst + (long) q * STRIDE;
			for (int i = 0; i < 4; i++) {
				long o = out + (long) i * STRIDE;
				MemoryUtil.memPutInt(o, hi[i]);
				MemoryUtil.memPutInt(o + 4, lo[i]);
				MemoryUtil.memPutInt(o + 8, color[i]);
				int eu = quantizeUv(u[i], cu);
				int ev = quantizeUv(v[i], cv);
				MemoryUtil.memPutInt(o + 12, eu | (ev << 16));
				MemoryUtil.memPutInt(o + 16, light[i]);
			}
		}
		if (clamped > 0) {
			CLAMPED_VERTICES.add(clamped);
		}
	}

	/** Expands compact vertices back to vanilla's layout (within the compact precision). */
	private static void decode(long src, long dst, int count) {
		for (int i = 0; i < count; i++) {
			long p = src + (long) i * STRIDE;
			long o = dst + (long) i * SRC_STRIDE;
			int hi = MemoryUtil.memGetInt(p);
			int lo = MemoryUtil.memGetInt(p + 4);
			for (int axis = 0; axis < 3; axis++) {
				int shift = axis * 10;
				int value = (((hi >>> shift) & 1023) << 10) | ((lo >>> shift) & 1023);
				MemoryUtil.memPutFloat(o + SRC_POS + axis * 4L, value / POS_SCALE - POS_ORIGIN);
			}
			MemoryUtil.memPutInt(o + SRC_COLOR, MemoryUtil.memGetInt(p + 8));
			int uv = MemoryUtil.memGetInt(p + 12);
			MemoryUtil.memPutFloat(o + SRC_UV0, (uv & 0xFFFF) / UV_SCALE);
			MemoryUtil.memPutFloat(o + SRC_UV0 + 4, (uv >>> 16) / UV_SCALE);
			int light = MemoryUtil.memGetInt(p + 16);
			MemoryUtil.memPutShort(o + SRC_UV2, (short) (light & 0xFF));
			MemoryUtil.memPutShort(o + SRC_UV2 + 2, (short) ((light >>> 8) & 0xFF));
		}
	}

	/** Fixed point of a section-local coordinate; negative when out of range (to be clamped). */
	private static int quantizePosition(float value) {
		int q = Math.round((value + POS_ORIGIN) * POS_SCALE);
		return q >= 0 && q <= POS_MAX ? q : Integer.MIN_VALUE | (q < 0 ? 0 : POS_MAX);
	}

	private static int clampPosition(int q) {
		return q & POS_MAX;
	}

	/** Rounds toward the quad's UV centre: exact for texel-aligned coordinates, otherwise inward. */
	private static int quantizeUv(float value, float centre) {
		float scaled = value * UV_SCALE;
		int q;
		if (value < centre) {
			q = (int) Math.ceil(scaled);
		} else if (value > centre) {
			q = (int) Math.floor(scaled);
		} else {
			q = Math.round(scaled);
		}
		return q < 0 ? 0 : Math.min(q, UV_MAX);
	}

	private static int clampByte(int value) {
		return value < 0 ? 0 : Math.min(value, 255);
	}
}
