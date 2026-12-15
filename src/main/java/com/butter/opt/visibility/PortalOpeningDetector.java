package com.butter.opt.visibility;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.ShaderPipelineHints;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.Direction;

/**
 * Detects real openings/portals (stairwells, shafts, windows, roof gaps, exposed edges)
 * so visibility traversal can expand selectively outside the compact vertical envelope.
 */
public final class PortalOpeningDetector {
	public boolean hasDownwardOrTransparentOpening(
		long sectionNode,
		long visMask,
		int secMinY,
		double cameraY,
		boolean isEmptyOrUncompiled,
		boolean hasTranslucentOrCutoutLayer
	) {
		if (isEmptyOrUncompiled || hasTranslucentOrCutoutLayer) {
			return true;
		}
		if (BitwiseVisibilityMask.hasVerticalOpeningTowardCamera(visMask, secMinY < cameraY)) {
			return true;
		}
		return expandedPortalSections.contains(sectionNode);
	}
	public static final int MAX_PORTAL_EXPANSION_DEPTH = 6;

	private final LongOpenHashSet expandedPortalSections = new LongOpenHashSet();
	private volatile int lastExpandedCount = 0;

	public void beginFrame() {
		expandedPortalSections.clear();
	}

	public void endFrame() {
		lastExpandedCount = expandedPortalSections.size();
	}

	/**
	 * Returns {@code true} if traversing from {@code parent} along {@code stepDir} passes
	 * through an actual visible opening rather than solid floor/ceiling occlusion.
	 */
	public boolean canExpandThroughOpening(
		SectionRenderDispatcher.RenderSection parent,
		Direction stepDir,
		Direction entryDir,
		int nextPortalDepth
	) {
		if (parent == null || stepDir == null || nextPortalDepth > MAX_PORTAL_EXPANSION_DEPTH) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.visibility.openingPortalExpansion) {
			return false;
		}
		ShaderPipelineHints hints = ButterVulkanApi.getInstance().getActivePipelineHints();
		if (hints.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.OPENING_PORTAL_EXPANSION)) {
			return false;
		}

		SectionMesh mesh = parent.getSectionMesh();
		if (mesh == null || !mesh.hasRenderableLayers()) {
			// Empty/open-air section acts as an open portal towards visible space.
			expandedPortalSections.add(parent.getSectionNode());
			return true;
		}

		boolean open;
		if (BitwiseVisibilityMask.isEnabled() && mesh instanceof BitwiseVisibilityMask.Holder holder) {
			long mask = holder.butter$getVisibilityBitmask();
			open = entryDir == null
				? BitwiseVisibilityMask.hasAnyOpeningTo(mask, stepDir)
				: BitwiseVisibilityMask.canSee(mask, entryDir.getOpposite(), stepDir);
		} else if (entryDir == null) {
			// From the camera's starting section, check if any face can see into stepDir.
			open = false;
			for (Direction face : Direction.values()) {
				if (face != stepDir && mesh.facesCanSeeEachother(face, stepDir)) {
					open = true;
					break;
				}
			}
		} else {
			Direction incomingFace = entryDir.getOpposite();
			open = mesh.facesCanSeeEachother(incomingFace, stepDir);
		}

		if (open) {
			expandedPortalSections.add(parent.getSectionNode());
		}
		return open;
	}

	public int getExpandedPortalCount() {
		return lastExpandedCount;
	}
}
