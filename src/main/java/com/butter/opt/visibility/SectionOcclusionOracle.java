package com.butter.opt.visibility;

import com.butter.opt.pacing.FramePacingBudget;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Answers "is this section hidden from the camera?" from the game's real visibility results:
 * vanilla's section occlusion graph (whose search reaches every section seen through open faces,
 * empty air included, regardless of the frustum) and Butter's surface cave culling.
 *
 * <p>Only a definite answer counts as hidden: while the graph isn't ready (right after a teleport,
 * before the camera's own section is known) or for sections outside the loaded view area, every
 * section counts as visible. Main/render thread only.
 */
public final class SectionOcclusionOracle {
	private static final SectionOcclusionOracle INSTANCE = new SectionOcclusionOracle();

	private final BlockPos.MutableBlockPos scratch = new BlockPos.MutableBlockPos();
	private long cachedFrame = Long.MIN_VALUE;
	private boolean ready;
	private SectionOcclusionGraph graph;
	private ViewArea viewArea;

	private SectionOcclusionOracle() {
	}

	public static SectionOcclusionOracle getInstance() {
		return INSTANCE;
	}

	private void refresh() {
		long frame = FramePacingBudget.getInstance().getFrameNumber();
		if (frame == cachedFrame) {
			return;
		}
		cachedFrame = frame;
		ready = false;
		graph = null;
		viewArea = null;
		try {
			Minecraft mc = Minecraft.getInstance();
			LevelRenderer renderer = mc.levelRenderer;
			if (renderer == null || mc.level == null || mc.gameRenderer == null) {
				return;
			}
			Camera camera = mc.gameRenderer.mainCamera();
			Vec3 cam = camera != null ? camera.position() : null;
			SectionOcclusionGraph g = renderer.sectionOcclusionGraph();
			ViewArea va = renderer.viewArea();
			if (cam == null || g == null || va == null) {
				return;
			}
			SectionRenderDispatcher.RenderSection camSection = va.getRenderSectionAt(
				scratch.set(Mth.floor(cam.x), Mth.floor(cam.y), Mth.floor(cam.z)));
			if (camSection == null || g.getNode(camSection) == null) {
				return;
			}
			graph = g;
			viewArea = va;
			ready = true;
		} catch (Throwable ignored) {
			ready = false;
		}
	}

	/** Drops references to the old level renderer's graph (world change, resource reload). */
	public void reset() {
		cachedFrame = Long.MIN_VALUE;
		ready = false;
		graph = null;
		viewArea = null;
	}

	/** Whether the graph is usable this frame (otherwise everything counts as visible). */
	public boolean isReady() {
		refresh();
		return ready;
	}

	/** True only when the section is loaded and neither reached by the graph nor kept by cave culling. */
	public boolean isSectionHidden(int sectionX, int sectionY, int sectionZ) {
		refresh();
		if (!ready) {
			return false;
		}
		SectionRenderDispatcher.RenderSection section = viewArea.getRenderSectionAt(scratch.set(
			SectionPos.sectionToBlockCoord(sectionX), SectionPos.sectionToBlockCoord(sectionY), SectionPos.sectionToBlockCoord(sectionZ)));
		if (section == null) {
			return false;
		}
		return graph.getNode(section) == null || SurfaceCaveCuller.getInstance().wasCulled(section.getSectionNode());
	}

	public boolean isSectionHidden(long sectionNode) {
		return isSectionHidden(SectionPos.x(sectionNode), SectionPos.y(sectionNode), SectionPos.z(sectionNode));
	}

	public boolean isPositionHidden(double x, double y, double z) {
		return isSectionHidden(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(y), SectionPos.blockToSectionCoord(z));
	}
}
