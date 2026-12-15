package com.butter.opt.render.direct;

import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.mixin.render.BufferBuilderAccessor;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.renderpearl.api.vertex.VertexFormatElement;
import net.minecraft.util.ARGB;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteOrder;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;

/**
 * Appends whole quads straight into a {@link BufferBuilder}'s memory, as Sodium's
 * {@code VertexBufferWriter} does: one capacity check and one bookkeeping update for the batch
 * instead of a virtual call, a capacity check and an element check per vertex attribute.
 *
 * <p>Used only when the consumer is exactly a vanilla {@code BufferBuilder} (a mod's wrapper or
 * subclass may need to see every vertex) building QUADS in the exact vanilla format the caller
 * writes, so a shader mod's extended format, outlines, glint and breaking overlays all keep the
 * vanilla path. The bytes written are the same as vanilla's own {@code BufferBuilder} writes.
 */
public final class DirectVertexWriter {
	private static final int MAX_VERTICES = 16777215;
	private static final boolean LITTLE_ENDIAN = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;

	/** Layout of {@link DefaultVertexFormat#ENTITY}: position, color, uv, overlay, light, normal. */
	public static final Layout ENTITY = Layout.of(DefaultVertexFormat.ENTITY, "Position", "Color", "UV0", "UV1", "UV2", "Normal");
	/** Layout of {@link DefaultVertexFormat#PARTICLE}: position, uv, color, light. */
	public static final Layout PARTICLE = Layout.of(DefaultVertexFormat.PARTICLE, "Position", "UV0", "Color", "UV2");
	/** Layout of {@link DefaultVertexFormat#POSITION_COLOR_TEX_LIGHTMAP} (text): position, color, uv, light. */
	public static final Layout TEXT = Layout.of(DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP, "Position", "Color", "UV0", "UV2");
	/** Layout of {@link DefaultVertexFormat#POSITION_TEX_COLOR} (GUI text and quads): position, uv, color. */
	public static final Layout POSITION_TEX_COLOR = Layout.of(DefaultVertexFormat.POSITION_TEX_COLOR, "Position", "UV0", "Color");

	static final LongAdder DIRECT_VERTICES = new LongAdder();
	static final LongAdder FALLBACK_VERTICES = new LongAdder();

	private static volatile boolean tripped;

	static {
		ButterConfigManager.addListener(ignored -> tripped = false);
	}

	private DirectVertexWriter() {
	}

	public static boolean isEnabled() {
		return !tripped && ButterConfigManager.get().modpackEntities.directVertexWrites;
	}

	/**
	 * Reserves {@code count} vertices of {@code layout} in {@code consumer} and returns the address
	 * of the first one, or 0 when the consumer can't take a direct write (the caller then uses the
	 * vanilla per-vertex calls). The vertices are counted as written: fill all of them.
	 */
	public static long begin(VertexConsumer consumer, Layout layout, int count) {
		if (!layout.valid || !LITTLE_ENDIAN || consumer == null || consumer.getClass() != BufferBuilder.class) {
			return 0L;
		}
		try {
			BufferBuilderAccessor builder = (BufferBuilderAccessor) consumer;
			if (builder.butter$format() != layout.format || builder.butter$topology() != PrimitiveTopology.QUADS || !builder.butter$building()) {
				return 0L;
			}
			// Validates the previous vertex exactly as vanilla does before starting a new one.
			builder.butter$endLastVertex();
			int vertices = builder.butter$vertices();
			if (vertices + count > MAX_VERTICES) {
				return 0L;
			}
			int size = layout.size;
			long ptr = builder.butter$buffer().reserve(size * count);
			builder.butter$setVertices(vertices + count);
			builder.butter$setVertexPointer(ptr + (long) size * (count - 1));
			builder.butter$setElementsToFill(0);
			DIRECT_VERTICES.add(count);
			return ptr;
		} catch (Throwable t) {
			trip(t);
			return 0L;
		}
	}

	static void countFallback(int vertices) {
		FALLBACK_VERTICES.add(vertices);
	}

	private static void trip(Throwable t) {
		if (!tripped) {
			tripped = true;
			ButterClientMod.LOGGER.warn("[Butter] Direct vertex writes disabled after an error; using vanilla vertex calls.", t);
		}
	}

	// ---- Attribute writers (same encodings as BufferBuilder) -----------------------------------

	public static void putPosition(long ptr, float x, float y, float z) {
		MemoryUtil.memPutFloat(ptr, x);
		MemoryUtil.memPutFloat(ptr + 4L, y);
		MemoryUtil.memPutFloat(ptr + 8L, z);
	}

	/** {@code argb} as vanilla's {@code setColor(int)} stores it. */
	public static void putColor(long ptr, int argb) {
		MemoryUtil.memPutInt(ptr, ARGB.toABGR(argb));
	}

	public static void putUv(long ptr, float u, float v) {
		MemoryUtil.memPutFloat(ptr, u);
		MemoryUtil.memPutFloat(ptr + 4L, v);
	}

	/** A packed light or overlay value (low 16 bits u, high 16 bits v). */
	public static void putPacked(long ptr, int packed) {
		MemoryUtil.memPutInt(ptr, packed);
	}

	public static void putNormal(long ptr, float x, float y, float z) {
		MemoryUtil.memPutByte(ptr, normalByte(x));
		MemoryUtil.memPutByte(ptr + 1L, normalByte(y));
		MemoryUtil.memPutByte(ptr + 2L, normalByte(z));
	}

	private static byte normalByte(float v) {
		float c = v < -1.0f ? -1.0f : (v > 1.0f ? 1.0f : v);
		return (byte) ((int) (c * 127.0f) & 0xFF);
	}

	public static long[] counters() {
		return new long[] {DIRECT_VERTICES.sum(), FALLBACK_VERTICES.sum(), CubeFastPath.CUBES.sum(), CubeFastPath.FALLBACK_CUBES.sum()};
	}

	public static String statsText(long[] start, int frames) {
		long[] now = counters();
		long direct = now[0] - start[0];
		long fallback = now[1] - start[1];
		long cubes = now[2] - start[2];
		long oddCubes = now[3] - start[3];
		if (!isEnabled()) {
			return "Escrita direta de vértices -> desligada" + (tripped ? " (após erro, veja o log)" : "") + System.lineSeparator();
		}
		double perFrame = frames > 0 ? 1.0 / frames : 0.0;
		long total = direct + fallback;
		return String.format(java.util.Locale.ROOT,
			"Escrita direta de vértices -> %.0f vértices por frame direto no buffer (%.0f%%), %.0f pelo caminho vanilla (consumidor embrulhado por outro mod, contorno, brilho ou formato de shader) | cubos de modelo: %.0f por frame no caminho rápido, %.0f com formato fora do padrão%n",
			direct * perFrame, total > 0 ? 100.0 * direct / total : 0.0, fallback * perFrame, cubes * perFrame, oddCubes * perFrame);
	}

	/** Byte offsets of the attributes a writer fills, read from the vanilla format itself. */
	public static final class Layout {
		final VertexFormat format;
		final boolean valid;
		public final int size;
		public final int[] offsets;

		private Layout(VertexFormat format, boolean valid, int size, int[] offsets) {
			this.format = format;
			this.valid = valid;
			this.size = size;
			this.offsets = offsets;
		}

		/** Valid only when the format has exactly these elements, so every element gets written. */
		static Layout of(VertexFormat format, String... names) {
			int[] offsets = new int[names.length];
			boolean valid = format != null;
			if (valid) {
				List<VertexFormatElement> elements = format.getElements();
				valid = elements.size() == names.length;
				for (int i = 0; valid && i < names.length; i++) {
					VertexFormatElement element = format.getElement(names[i]);
					if (element == null) {
						valid = false;
					} else {
						offsets[i] = element.offset();
					}
				}
			}
			if (!valid) {
				ButterClientMod.LOGGER.info("[Butter] Vertex format {} differs from what direct writes expect; that path stays vanilla.", format);
			}
			return new Layout(format, valid, format != null ? format.getVertexSize() : 0, offsets);
		}
	}
}
