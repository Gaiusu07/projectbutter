package com.butter.opt.visibility;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.ShaderPipelineHints;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Tracks whether the renderer is evaluating {@link VisibilityContextMode#MAIN_VIEW}
 * or {@link VisibilityContextMode#SHADOW_VIEW} and decides when view-driven envelope culling applies.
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

	/**
	 * Returns {@code true} when Butter's view-driven visibility envelope must be bypassed
	 * (mod disabled, feature toggled off, shader pack incompatibility hint, or shadow pass).
	 */
	public static boolean shouldBypassEnvelope() {
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled || !config.visibility.viewDrivenTraversal) {
			return true;
		}
		ShaderPipelineHints hints = ButterVulkanApi.getInstance().getActivePipelineHints();
		if (hints.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.VIEW_DRIVEN_TRAVERSAL)) {
			return true;
		}
		return MODE.get() == VisibilityContextMode.SHADOW_VIEW && hints.requiresShadowPass();
	}
}
