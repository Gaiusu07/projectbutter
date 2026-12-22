package com.butter.opt.chunk.lod;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.opt.chunk.mesh.ButterTerrainMesher;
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
	private static final int MAX_REFINE_PER_PASS = 16;
	/** Full-detail sections simplified per pass after the camera moved away; only when nothing waits to be refined. */
	private static final int MAX_COARSEN_PER_PASS = 4;
	private static final long PASS_INTERVAL_NANOS = 50_000_000L;
	/** With nothing to do and the same visible sections, look again only this often. */
	private static final long IDLE_INTERVAL_NANOS = 1_000_000_000L;
	private static final long REQUEST_MEMORY_NANOS = 3_000_000_000L;

	private static final SectionLod INSTANCE = new SectionLod();

	private final LongOpenHashSet requested = new LongOpenHashSet();
	private long requestedSince = System.nanoTime();
	private long lastPass;
	private boolean visibleChanged;
	private boolean idle;
	private long refined = 0L;
	private final double[] candDist = new double[MAX_REFINE_PER_PASS];
	private final long[] candNode = new long[MAX_REFINE_PER_PASS];
	private final long[] coarsenNode = new long[MAX_COARSEN_PER_PASS];
	private static boolean installed = false;
	/** Start distance in chunks the loaded terrain was built for; -1 while simplification is off. */
	private static int appliedStart = -1;

	private SectionLod() {
	}

	public static SectionLod getInstance() {
		return INSTANCE;
	}

	/** Rebuilds the terrain when the switch or the start distance changes, so the new setting shows at once. */
	public static synchronized void install() {
		if (installed) {
			return;
		}
		installed = true;
		appliedStart = startOf(ButterConfigManager.get());
		ButterConfigManager.addListener(SectionLod::onConfigChanged);
	}

	private static int startOf(ButterConfig config) {
		return isEnabled(config) ? config.vulkanChunk.lodStartChunks : -1;
	}

	private static synchronized void onConfigChanged(ButterConfig config) {
		int start = startOf(config);
		if (start == appliedStart) {
			return;
		}
		appliedStart = start;
		Minecraft mc = Minecraft.getInstance();
		if (mc != null) {
			mc.execute(() -> {
				if (mc.levelExtractor != null && mc.level != null) {
					com.butter.opt.chunk.cache.SectionMeshCache.rebuildAll(mc);
				}
			});
		}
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

	/** Render thread: the visible section list was filled again. */
	public void afterVisibleSections() {
		visibleChanged = true;
	}

	/**
	 * Render thread, every frame: at most every {@link #PASS_INTERVAL_NANOS}, queue rebuilds for the
	 * visible simplified sections furthest inside full-detail range, a few at a time so the rebuilds
	 * spread over frames. Runs on time and not on changes of the visible list, which stop when the
	 * camera does: whatever was still waiting would stay simplified, however close. When none wait, a few visible full-detail sections the
	 * camera has moved away from are simplified; otherwise terrain once seen up close would stay
	 * in full detail for as long as it is loaded.
	 */
	public void onFrame(List<SectionRenderDispatcher.RenderSection> visible) {
		long now = System.nanoTime();
		if (now - lastPass < (idle && !visibleChanged ? IDLE_INTERVAL_NANOS : PASS_INTERVAL_NANOS)) {
			return;
		}
		lastPass = now;
		visibleChanged = false;
		ButterConfig config = ButterConfigManager.get();
		boolean enabled = isEnabled(config);
		Minecraft mc = Minecraft.getInstance();
		if (visible == null || mc == null || mc.levelExtractor == null) {
			return;
		}
		if (now - requestedSince > REQUEST_MEMORY_NANOS) {
			requested.clear();
			requestedSince = now;
		}

		long cam = ViewDrivenVisibilityEngine.getInstance().getCameraSectionNode();
		int camX = SectionPos.x(cam);
		int camZ = SectionPos.z(cam);
		double refineFrom = config.vulkanChunk.lodStartChunks - HYSTERESIS;
		int found = 0;
		int coarsen = 0;
		boolean canCoarsen = enabled && ButterTerrainMesher.getInstance().isFullMesherEnabled();
		double coarsenFrom = config.vulkanChunk.lodStartChunks + HYSTERESIS;
		for (int i = 0, n = visible.size(); i < n; i++) {
			SectionRenderDispatcher.RenderSection section = visible.get(i);
			if (section == null) {
				continue;
			}
			SectionMesh mesh = section.getSectionMesh();
			if (mesh == null || mesh == CompiledSectionMesh.UNCOMPILED) {
				continue;
			}
			int level = FacingGroupsHolder.lodLevel(mesh);
			if (level == LEVEL_FULL && canCoarsen && coarsen < MAX_COARSEN_PER_PASS && mesh.hasRenderableLayers()) {
				long far = section.getSectionNode();
				if (horizontalDistance(camX, camZ, SectionPos.x(far), SectionPos.z(far)) >= coarsenFrom + DITHER_BAND * dither(far)
					&& !requested.contains(far)) {
					coarsenNode[coarsen++] = far;
				}
			}
			if (level != LEVEL_SIMPLIFIED) {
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
		idle = found == 0 && coarsen == 0;
		for (int k = 0; k < found; k++) {
			long node = candNode[k];
			requested.add(node);
			mc.levelExtractor.setSectionDirty(SectionPos.x(node), SectionPos.y(node), SectionPos.z(node));
			refined++;
			candNode[k] = 0L;
		}
		if (found == 0) {
			for (int k = 0; k < coarsen; k++) {
				long node = coarsenNode[k];
				requested.add(node);
				mc.levelExtractor.setSectionDirty(SectionPos.x(node), SectionPos.y(node), SectionPos.z(node));
			}
		}
	}

	public long getRefinedCount() {
		return refined;
	}
}
