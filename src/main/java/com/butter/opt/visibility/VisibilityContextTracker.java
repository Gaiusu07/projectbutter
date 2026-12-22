package com.butter.opt.visibility;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.ShaderPipelineHints;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Tracks whether the renderer is evaluating {@link VisibilityContextMode#MAIN_VIEW}
 * or {@link VisibilityContextMode#SHADOW_VIEW} and which of Butter's view rules apply to it.
 */
public final class VisibilityContextTracker {
	private static final AtomicReference<VisibilityContextMode> MODE =
		new AtomicReference<>(VisibilityContextMode.MAIN_VIEW);

	private VisibilityContextTracker() {
	}

	public static void setMode(VisibilityContextMode mode) {
		MODE.set(Objects.requireNonNull(mode, "mode must not be null"));
	}

	public static void beginShadowView() {
		MODE.set(VisibilityContextMode.SHADOW_VIEW);
	}

	public static void endShadowView() {
		MODE.set(VisibilityContextMode.MAIN_VIEW);
	}

	public static VisibilityContextMode getMode() {
		return MODE.get();
	}

	/** Whether the game's list of visible sections must be left alone: a shadow pass sees from elsewhere, and a shader pack can ask for it. */
	public static boolean isTrimmingBlocked() {
		return !ButterConfigManager.get().general.modEnabled || MODE.get() == VisibilityContextMode.SHADOW_VIEW || isBlockedByShaderPack();
	}

	/** Whether chunk sections are built in the game's own order instead of the ones in view first. */
	public static boolean usesVanillaBuildOrder() {
		ButterConfig config = ButterConfigManager.get();
		return !config.general.modEnabled || !config.visibility.viewDrivenTraversal || isBlockedByShaderPack();
	}

	private static boolean isBlockedByShaderPack() {
		return ButterVulkanApi.getInstance().getActivePipelineHints()
			.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.VIEW_DRIVEN_TRAVERSAL);
	}
}
