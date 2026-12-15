package com.butter.api.vulkan;

/**
 * Integration bridge implemented by an external Vulkan Shader Loader mod
 * (such as a .zip + SPIR-V shader loader) to attach to Butter without mixin conflicts.
 */
public interface ButterShaderBridge {
	/**
	 * Stable identifier for the external shader backend (for example, {@code "butter-iris-vk"}).
	 */
	String getBackendId();

	/**
	 * Human-readable backend display name shown in Butter's status UI.
	 */
	String getDisplayName();

	/**
	 * Version string of the external shader backend.
	 */
	String getVersion();

	/**
	 * Returns {@code true} when a shader pack is currently loaded and actively rendering.
	 */
	boolean isShaderPackActive();

	/**
	 * Returns the active shader pack name, if any.
	 */
	default String getActiveShaderPackName() {
		return "Nenhum";
	}

	/**
	 * Preferred vertex layout mode while this bridge is registered.
	 */
	default VertexLayoutMode getPreferredVertexLayout() {
		return isShaderPackActive() ? VertexLayoutMode.EXTENDED_SHADER : VertexLayoutMode.COMPACT;
	}

	/**
	 * Pipeline hints requested by the currently loaded shader pack.
	 */
	default ShaderPipelineHints getPipelineHints() {
		return ShaderPipelineHints.DEFAULT;
	}

	/**
	 * Optional render phase listener supplied by the shader backend itself.
	 */
	default RenderPhaseListener getRenderPhaseListener() {
		return null;
	}

	/**
	 * Called when this bridge becomes the active backend in {@link ButterVulkanApi}.
	 */
	default void onBridgeRegistered() {
	}

	/**
	 * Called when this bridge is replaced or unregistered from {@link ButterVulkanApi}.
	 */
	default void onBridgeUnregistered() {
	}
}
