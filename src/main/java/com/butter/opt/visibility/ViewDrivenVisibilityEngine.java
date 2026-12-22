package com.butter.opt.visibility;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.metrics.ButterDiagnostics;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * The camera pose shared by Butter's visibility rules, and the place where the game's list of visible sections is
 * trimmed.
 *
 * <p>That list comes from the game's occlusion graph, which already follows open faces from the camera and keeps what is
 * inside the view. Walking it a second time removes about 1% of the sections and costs far more than drawing them, and
 * any shortcut in such a walk makes land disappear, so in a cave or under a roof the list is used as it is. With open sky
 * above the camera, {@link SurfaceCaveCuller} drops the sections buried below the surface.
 */
public final class ViewDrivenVisibilityEngine {
	private static final ViewDrivenVisibilityEngine INSTANCE = new ViewDrivenVisibilityEngine();

	private final CameraMotion motion = new CameraMotion();

	private volatile boolean cameraOutdoors = true;
	private volatile long cameraSectionNode = 0L;
	private volatile boolean cameraUpdated = false;

	private volatile int lastCandidateCount = 0;
	private volatile int lastAcceptedCount = 0;

	private ViewDrivenVisibilityEngine() {
	}

	public static ViewDrivenVisibilityEngine getInstance() {
		return INSTANCE;
	}

	/** Takes the frame's camera pose, before the occlusion graph is updated. */
	public void onCameraUpdate(CameraRenderState camera) {
		if (camera == null || camera.pos == null) {
			return;
		}
		Vec3 pos = camera.pos;
		if (!Double.isFinite(pos.x) || !Double.isFinite(pos.y) || !Double.isFinite(pos.z)) {
			this.cameraUpdated = false;
			return;
		}
		BlockPos block = camera.blockPos != null ? camera.blockPos : BlockPos.containing(pos);
		this.cameraSectionNode = SectionPos.asLong(block);
		ClientLevel level = Minecraft.getInstance().level;
		this.cameraOutdoors = level == null || isUnderOpenSky(level, block);
		this.motion.update(camera);
		this.cameraUpdated = true;
	}

	/**
	 * Whether the camera stands on the surface: it sees the sky, or only leaves are above it (a forest). Under a roof the
	 * shaft or cellar below it is hidden from the height map, so the buried rule cannot be used there.
	 */
	private static boolean isUnderOpenSky(ClientLevel level, BlockPos pos) {
		return level.isOutsideBuildHeight(pos)
			|| level.canSeeSky(pos)
			|| level.canSeeSky(pos.above(2))
			|| level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, pos.getX(), pos.getZ()) <= pos.getY();
	}

	/** Trims the sections the game found visible this frame. Main view only: shadow passes keep every section. */
	public void filterVisibleSections(
		List<SectionRenderDispatcher.RenderSection> visibleSections,
		List<SectionRenderDispatcher.RenderSection> nearbySections
	) {
		if (visibleSections == null) {
			return;
		}
		int candidates = visibleSections.size();
		lastCandidateCount = candidates;
		lastAcceptedCount = candidates;
		if (!cameraUpdated || candidates <= 1 || VisibilityContextTracker.isTrimmingBlocked()) {
			return;
		}
		ButterDiagnostics diagnostics = ButterDiagnostics.getInstance();
		diagnostics.recordSectionsVisited(candidates);
		ButterConfig config = ButterConfigManager.get();
		ClientLevel level = Minecraft.getInstance().level;
		if (!cameraOutdoors || level == null || !SurfaceCaveCuller.isEnabled(config)) {
			return;
		}
		try {
			int buried = SurfaceCaveCuller.getInstance().cull(level, visibleSections, nearbySections, cameraSectionNode);
			diagnostics.recordSectionsCulledByVisGraph(buried);
			lastAcceptedCount = visibleSections.size();
		} catch (Throwable t) {
			diagnostics.recordFallback();
			ButterClientMod.LOGGER.warn("[Butter] Visible section filter failed; keeping the game's list.", t);
		}
	}

	/**
	 * Computes a view-weighted priority score for chunk meshing tasks (lower score = polled first).
	 */
	public double scoreSectionTask(BlockPos renderOrigin, Vec3 cameraPos) {
		double cx = renderOrigin.getX() + 8.0;
		double cy = renderOrigin.getY() + 8.0;
		double cz = renderOrigin.getZ() + 8.0;
		double distSq = renderOrigin.distToCenterSqr(cameraPos);
		if (!cameraUpdated) {
			return distSq;
		}
		double alignment = motion.alignmentScore(cameraPos.x, cameraPos.y, cameraPos.z, cx, cy, cz);
		double weight;
		if (alignment >= 0.7) {
			weight = 0.35;
		} else if (alignment >= 0.0) {
			weight = 0.45 + (1.0 - alignment) * 1.15;
		} else {
			weight = 2.4;
		}
		return distSq * weight;
	}

	public long getCameraSectionNode() {
		return cameraSectionNode;
	}

	public CameraMotion getMotion() {
		return motion;
	}

	public int getLastCandidateCount() {
		return lastCandidateCount;
	}

	public int getLastAcceptedCount() {
		return lastAcceptedCount;
	}

	public void reset() {
		cameraUpdated = false;
		cameraOutdoors = true;
		lastCandidateCount = 0;
		lastAcceptedCount = 0;
		motion.reset();
		SurfaceCaveCuller.getInstance().reset();
	}
}
