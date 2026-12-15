package com.butter.api.vulkan;

/**
 * Lightweight listener invoked before and after each {@link RenderPhase}.
 */
public interface RenderPhaseListener {
	/**
	 * Invoked immediately before Butter or vanilla begins executing {@code phase}.
	 */
	default void onBeforePhase(RenderPhase phase, VulkanFrameContext context) {
	}

	/**
	 * Invoked immediately after {@code phase} completes.
	 */
	default void onAfterPhase(RenderPhase phase, VulkanFrameContext context) {
	}

	/**
	 * Ordering priority among registered listeners (lower values run first).
	 */
	default int getPriority() {
		return 0;
	}
}
