package com.butter.opt.chunk.lod;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.opt.chunk.mesh.FacingGroupsHolder;
import com.butter.opt.visibility.ViewDrivenVisibilityEngine;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.SectionPos;

import java.util.List;

/**
 * Distant terrain level of detail. Sections at least {@code lodStartChunks} away (horizontally)
 * are meshed simplified ({@code ButterTerrainMesher#compileSimplified}); this class picks the level
 * a compile uses and, as the camera moves, asks for rebuilds of sections whose level no longer
 * fits. A margin of {@link #HYSTERESIS} sections on each side keeps a section from flipping
 * between levels while the camera wanders around the threshold.
 */
public final class SectionLod {
	public static final int LEVEL_FULL = 0;
	public static final int LEVEL_SIMPLIFIED = 1;
	private static final double HYSTERESIS = 1.5;
	/** Width, in chunks, of the band over which sections return to full detail one by one. */
	private static final double DITHER_BAND = 4.0;
	/** Simplified sections sent back to full detail per pass, nearest first. */
	private static final int MAX_REFINE_PER_PASS = 12;
	private static final int PASS_INTERVAL_FRAMES = 6;
	private static final long REQUEST_MEMORY_NANOS = 3_000_000_000L;

	private static final SectionLod INSTANCE = new SectionLod();

	private final LongOpenHashSet requested = new LongOpenHashSet();
	private long requestedSince = System.nanoTime();
	private int framesSincePass = 0;
	private long refined = 0L;
	private final double[] candDist = new double[MAX_REFINE_PER_PASS];
	private final long[] candNode = new long[MAX_REFINE_PER_PASS];

	private SectionLod() {
	}

	public static SectionLod getInstance() {
		return INSTANCE;
	}

	public static boolean isEnabled(ButterConfig config) {
		return config.general.modEnabled && config.vulkanChunk.distantChunkLod;
	}

	/** Level a section compiled now should use (worker threads). */
	public static int levelForCompile(SectionPos pos) {
		ButterConfig config = ButterConfigManager.get();
		if (!isEnabled(config)) {
			return LEVEL_FULL;
		}
		long cam = ViewDrivenVisibilityEngine.getInstance().getCameraSectionNode();
		double d = horizontalDistance(SectionPos.x(cam), SectionPos.z(cam), pos.getX(), pos.getZ());
		return d >= config.vulkanChunk.lodStartChunks ? LEVEL_SIMPLIFIED : LEVEL_FULL;
	}

	/** Stable value in [0, 1) per section, so its own refine distance never changes. */
	private static double dither(long node) {
		long h = node * 0x9E3779B97F4A7C15L;
		h ^= h >>> 31;
		h *= 0xBF58476D1CE4E5B9L;
		h ^= h >>> 29;
		return (h >>> 11) * 0x1.0p-53;
	}

	private static double horizontalDistance(int camX, int camZ, int x, int z) {
		double dx = x - camX;
		double dz = z - camZ;
		return Math.sqrt(dx * dx + dz * dz);
	}

	/**
	 * Render thread, after the visible section list is final: every few frames, queue rebuilds for
	 * the nearest visible simplified sections that came within full-detail range, a few at a time
	 * so the rebuilds spread over frames. Sections moving away keep their full mesh: simplifying
	 * them again would only add work.
	 */
	public void afterVisibleSections(List<SectionRenderDispatcher.RenderSection> visible) {
		if (++framesSincePass < PASS_INTERVAL_FRAMES) {
			return;
		}
		framesSincePass = 0;
		ButterConfig config = ButterConfigManager.get();
		boolean enabled = isEnabled(config);
		Minecraft mc = Minecraft.getInstance();
		if (visible == null || mc == null || mc.levelExtractor == null) {
			return;
		}
		long now = System.nanoTime();
		if (now - requestedSince > REQUEST_MEMORY_NANOS) {
			requested.clear();
			requestedSince = now;
		}

		long cam = ViewDrivenVisibilityEngine.getInstance().getCameraSectionNode();
		int camX = SectionPos.x(cam);
		int camZ = SectionPos.z(cam);
		double refineFrom = config.vulkanChunk.lodStartChunks - HYSTERESIS;
		int found = 0;
		for (int i = 0, n = visible.size(); i < n; i++) {
			SectionRenderDispatcher.RenderSection section = visible.get(i);
			if (section == null) {
				continue;
			}
			SectionMesh mesh = section.getSectionMesh();
			if (mesh == null || mesh == CompiledSectionMesh.UNCOMPILED || FacingGroupsHolder.lodLevel(mesh) != LEVEL_SIMPLIFIED) {
				continue;
			}
			long node = section.getSectionNode();
			double d = horizontalDistance(camX, camZ, SectionPos.x(node), SectionPos.z(node));
			// Each section returns to full detail at its own distance, spread over a band of
			// DITHER_BAND chunks, so the change shows up scattered instead of as a wave.
			// Priority: how far past its own distance the section is (LOD off: all, nearest first).
			double priority;
			if (enabled) {
				double own = refineFrom - DITHER_BAND * dither(node);
				if (d >= own || requested.contains(node)) {
					continue;
				}
				priority = d - own;
			} else {
				if (requested.contains(node)) {
					continue;
				}
				priority = d;
			}
			// Keep the MAX_REFINE_PER_PASS nearest (insertion into a small sorted array).
			int slot;
			if (found < MAX_REFINE_PER_PASS) {
				slot = found++;
			} else if (candDist[MAX_REFINE_PER_PASS - 1] > priority) {
				slot = MAX_REFINE_PER_PASS - 1;
			} else {
				continue;
			}
			while (slot > 0 && candDist[slot - 1] > priority) {
				candDist[slot] = candDist[slot - 1];
				candNode[slot] = candNode[slot - 1];
				slot--;
			}
			candDist[slot] = priority;
			candNode[slot] = node;
		}
		for (int k = 0; k < found; k++) {
			long node = candNode[k];
			requested.add(node);
			mc.levelExtractor.setSectionDirty(SectionPos.x(node), SectionPos.y(node), SectionPos.z(node));
			refined++;
			candNode[k] = 0L;
		}
	}

	public long getRefinedCount() {
		return refined;
	}
}
