package com.butter.opt.chunk.vertex;

import com.butter.api.vulkan.VertexLayoutMode;
import com.butter.core.ButterClientMod;
import com.butter.metrics.ButterDiagnostics;
import com.butter.opt.chunk.CompactTerrainVertexEncoder;
import com.butter.opt.chunk.CompactTerrainVertexWriter;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.SectionPos;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates compiled chunk vertex emission for both {@link VertexLayoutMode#COMPACT}
 * and {@link VertexLayoutMode#EXTENDED_SHADER}, with automatic safe fallback.
 */
public final class ButterVertexEncoder {
	private static final ButterVertexEncoder INSTANCE = new ButterVertexEncoder();

	private final AtomicBoolean fallbackTripped = new AtomicBoolean(false);

	private ButterVertexEncoder() {
	}

	public static ButterVertexEncoder getInstance() {
		return INSTANCE;
	}

	public void encodeCompiledSection(SectionPos sectionPos, SectionCompiler.Results results) {
		if (fallbackTripped.get() || sectionPos == null || results == null) {
			return;
		}
		try {
			VertexLayoutMode mode = ButterVertexFormat.resolveActiveMode();
			if (mode == VertexLayoutMode.EXTENDED_SHADER || CompactTerrainVertexWriter.getInstance().isEnabled()) {
				CompactTerrainVertexWriter.getInstance().writeSectionMeshes(sectionPos, results);
			} else {
				CompactTerrainVertexEncoder.getInstance().compactSectionResults(sectionPos, results);
			}
		} catch (Throwable t) {
			tripFallback("encodeCompiledSection", t);
		}
	}

	public void reset() {
		fallbackTripped.set(false);
		CompactTerrainVertexWriter.getInstance().reset();
	}

	public void tripFallback(String stage, Throwable error) {
		if (fallbackTripped.compareAndSet(false, true)) {
			ButterDiagnostics.getInstance().recordFallback();
			ButterClientMod.LOGGER.warn(
				"[Butter] ButterVertexEncoder tripped safe fallback at {}: {}",
				stage,
				error != null ? error.getMessage() : "unknown error",
				error
			);
		}
	}
}
