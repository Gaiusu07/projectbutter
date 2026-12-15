package com.butter.api.vulkan;

import com.butter.core.ButterClientMod;
import com.butter.opt.chunk.ChunkMeshBufferPool;
import com.butter.opt.chunk.VulkanChunkUploadCoalescer;
import com.butter.opt.visibility.VisibilityContextTracker;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Central singleton registry and SPI entry point for external Vulkan shader backends,
 * extensible vertex format descriptors, render phase hooks, and shader pipeline hints.
 */
public final class ButterVulkanApi {
	private static final ButterVulkanApi INSTANCE = new ButterVulkanApi();

	private final AtomicReference<ButterShaderBridge> shaderBackend = new AtomicReference<>();
	private final AtomicReference<VulkanVertexFormatProvider> vertexFormatProvider =
		new AtomicReference<>(new DefaultVulkanVertexFormatProvider());
	private final CopyOnWriteArrayList<RenderPhaseListener> phaseListeners = new CopyOnWriteArrayList<>();
	private final AtomicReference<BlockMaterialIdProvider> materialIdProvider = new AtomicReference<>();
	private final CopyOnWriteArrayList<SectionGeometryListener> geometryListeners = new CopyOnWriteArrayList<>();

	private ButterVulkanApi() {
	}

	public static ButterVulkanApi getInstance() {
		return INSTANCE;
	}

	/**
	 * Registers (or replaces) the active {@link ButterShaderBridge} implementation.
	 */
	public void registerShaderBackend(ButterShaderBridge bridge) {
		Objects.requireNonNull(bridge, "bridge must not be null");
		ButterShaderBridge previous = shaderBackend.getAndSet(bridge);
		if (previous != null && previous != bridge) {
			safeUnregisterCallback(previous);
		}
		try {
			bridge.onBridgeRegistered();
		} catch (Exception e) {
			ButterClientMod.LOGGER.warn("[Butter] Error in onBridgeRegistered for {}", bridge.getBackendId(), e);
		}
		notifyBackendStateChanged();
		ButterClientMod.LOGGER.info("Registered Vulkan shader backend: {} ({})",
			bridge.getDisplayName(), bridge.getVersion());
	}

	/**
	 * Unregisters the given bridge instance if it is currently registered.
	 */
	public boolean unregisterShaderBackend(ButterShaderBridge bridge) {
		Objects.requireNonNull(bridge, "bridge must not be null");
		if (shaderBackend.compareAndSet(bridge, null)) {
			safeUnregisterCallback(bridge);
			notifyBackendStateChanged();
			return true;
		}
		return false;
	}

	/**
	 * Unregisters whichever shader bridge is currently active.
	 */
	public void unregisterShaderBackend() {
		ButterShaderBridge previous = shaderBackend.getAndSet(null);
		if (previous != null) {
			safeUnregisterCallback(previous);
			notifyBackendStateChanged();
		}
	}

	private static void notifyBackendStateChanged() {
		VisibilityContextTracker.endShadowView();
		VulkanChunkUploadCoalescer.getInstance().reset();
		ChunkMeshBufferPool.getInstance().invalidateScratchBuffers();
	}

	private static void safeUnregisterCallback(ButterShaderBridge bridge) {
		try {
			bridge.onBridgeUnregistered();
		} catch (Exception e) {
			ButterClientMod.LOGGER.warn("[Butter] Error in onBridgeUnregistered for {}", bridge.getBackendId(), e);
		}
	}

	public Optional<ButterShaderBridge> getShaderBackend() {
		return Optional.ofNullable(shaderBackend.get());
	}

	public boolean isShaderBackendRegistered() {
		return shaderBackend.get() != null;
	}

	/**
	 * Returns {@code true} if a shader bridge is registered and currently has an active shader pack.
	 */
	/**
	 * Builds an extra terrain pass (shadow cascade, reflection) from Butter's resident geometry with
	 * the request's camera. Call on the render thread with no render pass open, then draw the result
	 * inside your own render pass in the same frame. Returns {@link PreparedTerrainPass#EMPTY} when
	 * Butter is not drawing terrain this frame.
	 */
	/**
	 * Sets (or clears, with {@code null}) the block-to-material mapping. Sections meshed afterwards
	 * carry per-quad IDs; call {@code Minecraft.getInstance().levelExtractor.allChanged()} to remesh
	 * what is already loaded.
	 */
	public void setBlockMaterialIdProvider(BlockMaterialIdProvider provider) {
		materialIdProvider.set(provider);
	}

	public BlockMaterialIdProvider getBlockMaterialIdProvider() {
		return materialIdProvider.get();
	}

	public void addSectionGeometryListener(SectionGeometryListener listener) {
		geometryListeners.addIfAbsent(Objects.requireNonNull(listener, "listener"));
	}

	public void removeSectionGeometryListener(SectionGeometryListener listener) {
		geometryListeners.remove(listener);
	}

	public boolean hasSectionGeometryListeners() {
		return !geometryListeners.isEmpty();
	}

	/** Internal: called by Butter's upload path. */
	public void notifySectionLayerUploaded(long sectionNode, net.minecraft.client.renderer.chunk.ChunkSectionLayer layer,
			long regionKey, int baseVertex, int vertexCount, int[] quadMaterialIds) {
		for (SectionGeometryListener l : geometryListeners) {
			try {
				l.onSectionLayerUploaded(sectionNode, layer, regionKey, baseVertex, vertexCount, quadMaterialIds);
			} catch (Exception e) {
				ButterClientMod.LOGGER.warn("[Butter] SectionGeometryListener upload error", e);
			}
		}
	}

	/** Internal: called when defragmentation moves a section layer. */
	public void notifySectionLayerMoved(long sectionNode, net.minecraft.client.renderer.chunk.ChunkSectionLayer layer,
			long regionKey, int newBaseVertex) {
		for (SectionGeometryListener l : geometryListeners) {
			try {
				l.onSectionLayerMoved(sectionNode, layer, regionKey, newBaseVertex);
			} catch (Exception e) {
				ButterClientMod.LOGGER.warn("[Butter] SectionGeometryListener move error", e);
			}
		}
	}

	/** Internal: called when Butter drops all terrain geometry. */
	public void notifyAllSectionsCleared() {
		for (SectionGeometryListener l : geometryListeners) {
			try {
				l.onAllSectionsCleared();
			} catch (Exception e) {
				ButterClientMod.LOGGER.warn("[Butter] SectionGeometryListener clear error", e);
			}
		}
	}

	/** Internal: called when a section's geometry is dropped. */
	public void notifySectionRemoved(long sectionNode) {
		for (SectionGeometryListener l : geometryListeners) {
			try {
				l.onSectionRemoved(sectionNode);
			} catch (Exception e) {
				ButterClientMod.LOGGER.warn("[Butter] SectionGeometryListener remove error", e);
			}
		}
	}

	public PreparedTerrainPass prepareTerrainPass(TerrainPassRequest request) {
		Objects.requireNonNull(request, "request must not be null");
		try {
			return com.butter.opt.chunk.region.AuxTerrainPassRenderer.getInstance().prepare(request);
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Terrain pass '{}' failed to prepare", request.label(), t);
			return PreparedTerrainPass.EMPTY;
		}
	}

	public static boolean isShaderBackendActive() {
		ButterShaderBridge bridge = INSTANCE.shaderBackend.get();
		return bridge != null && bridge.isShaderPackActive();
	}

	/**
	 * Convenience static helper delegating to {@link #registerShaderBackend(ButterShaderBridge)}.
	 */
	public static void registerBackend(ButterShaderBridge bridge) {
		INSTANCE.registerShaderBackend(bridge);
	}

	public VulkanVertexFormatProvider getVertexFormatProvider() {
		return vertexFormatProvider.get();
	}

	public void setVertexFormatProvider(VulkanVertexFormatProvider provider) {
		vertexFormatProvider.set(Objects.requireNonNull(provider, "provider must not be null"));
	}

	public VertexLayoutMode getActiveVertexLayoutMode() {
		return vertexFormatProvider.get().getActiveLayoutMode();
	}

	public ShaderPipelineHints getActivePipelineHints() {
		ButterShaderBridge bridge = shaderBackend.get();
		if (bridge != null && bridge.isShaderPackActive()) {
			ShaderPipelineHints hints = bridge.getPipelineHints();
			return hints != null ? hints : ShaderPipelineHints.DEFAULT;
		}
		return ShaderPipelineHints.DEFAULT;
	}

	public void registerRenderPhaseListener(RenderPhaseListener listener) {
		Objects.requireNonNull(listener, "listener must not be null");
		synchronized (phaseListeners) {
			if (!phaseListeners.contains(listener)) {
				List<RenderPhaseListener> sorted = new ArrayList<>(phaseListeners);
				sorted.add(listener);
				sorted.sort(Comparator.comparingInt(RenderPhaseListener::getPriority));
				phaseListeners.clear();
				phaseListeners.addAll(sorted);
			}
		}
	}

	public void unregisterRenderPhaseListener(RenderPhaseListener listener) {
		if (listener != null) {
			phaseListeners.remove(listener);
		}
	}

	/**
	 * Fast lock-free check for whether any {@link RenderPhaseListener} or active shader bridge
	 * listener is registered, allowing chunk render groups to skip frame-context allocation.
	 */
	public boolean hasActivePhaseListeners() {
		if (!phaseListeners.isEmpty()) {
			return true;
		}
		ButterShaderBridge bridge = shaderBackend.get();
		return bridge != null && bridge.isShaderPackActive() && bridge.getRenderPhaseListener() != null;
	}

	/**
	 * Dispatches pre-phase callbacks to the active bridge listener (if any) and registered listeners.
	 */
	public void dispatchBeforePhase(RenderPhase phase, VulkanFrameContext context) {
		if (phase == RenderPhase.SHADOW_PASS) {
			VisibilityContextTracker.beginShadowView();
		}
		ButterShaderBridge bridge = shaderBackend.get();
		RenderPhaseListener bridgeListener = (bridge != null && bridge.isShaderPackActive())
			? bridge.getRenderPhaseListener()
			: null;

		if (bridgeListener == null && phaseListeners.isEmpty()) {
			return;
		}

		Objects.requireNonNull(phase, "phase must not be null");
		Objects.requireNonNull(context, "context must not be null");

		if (bridgeListener != null) {
			try {
				bridgeListener.onBeforePhase(phase, context);
			} catch (Exception e) {
				ButterClientMod.LOGGER.warn("[Butter] Shader bridge beforePhase error during {}", phase, e);
			}
		}
		for (RenderPhaseListener listener : phaseListeners) {
			try {
				listener.onBeforePhase(phase, context);
			} catch (Exception e) {
				ButterClientMod.LOGGER.warn("[Butter] RenderPhaseListener beforePhase error during {}", phase, e);
			}
		}
	}

	/**
	 * Dispatches post-phase callbacks to registered listeners and the active bridge listener (if any).
	 */
	public void dispatchAfterPhase(RenderPhase phase, VulkanFrameContext context) {
		try {
			ButterShaderBridge bridge = shaderBackend.get();
			RenderPhaseListener bridgeListener = (bridge != null && bridge.isShaderPackActive())
				? bridge.getRenderPhaseListener()
				: null;

			if (bridgeListener == null && phaseListeners.isEmpty()) {
				return;
			}

			Objects.requireNonNull(phase, "phase must not be null");
			Objects.requireNonNull(context, "context must not be null");

			for (RenderPhaseListener listener : phaseListeners) {
				try {
					listener.onAfterPhase(phase, context);
				} catch (Exception e) {
					ButterClientMod.LOGGER.warn("[Butter] RenderPhaseListener afterPhase error during {}", phase, e);
				}
			}
			if (bridgeListener != null) {
				try {
					bridgeListener.onAfterPhase(phase, context);
				} catch (Exception e) {
					ButterClientMod.LOGGER.warn("[Butter] Shader bridge afterPhase error during {}", phase, e);
				}
			}
		} finally {
			if (phase == RenderPhase.SHADOW_PASS) {
				VisibilityContextTracker.endShadowView();
			}
		}
	}

	/**
	 * UI compatibility helper indicating whether an external Vulkan shader backend is actively connected.
	 */
	public static boolean isExternalShaderPipelineConnected() {
		return isShaderBackendActive();
	}

	/**
	 * Human-readable status string shown in logs.
	 */
	public static String getStatusLabel() {
		ButterShaderBridge bridge = INSTANCE.shaderBackend.get();
		VertexLayoutMode mode = INSTANCE.getActiveVertexLayoutMode();
		if (bridge != null && bridge.isShaderPackActive()) {
			String name = bridge.getDisplayName() != null ? bridge.getDisplayName() : bridge.getBackendId();
			String pack = bridge.getActiveShaderPackName() != null ? bridge.getActiveShaderPackName() : "Ativo";
			return name + " [" + pack + " | " + mode.name() + "]";
		}
		if (bridge != null) {
			String name = bridge.getDisplayName() != null ? bridge.getDisplayName() : bridge.getBackendId();
			return name + " (sem shader pack | " + mode.name() + ")";
		}
		return "Nenhum Shader Backend conectado (" + mode.name() + ")";
	}

	/**
	 * Localized status text shown in {@code ButterConfigScreen}.
	 */
	public static Component getStatusComponent() {
		ButterShaderBridge bridge = INSTANCE.shaderBackend.get();
		VertexLayoutMode mode = INSTANCE.getActiveVertexLayoutMode();
		if (bridge != null && bridge.isShaderPackActive()) {
			String name = bridge.getDisplayName() != null ? bridge.getDisplayName() : bridge.getBackendId();
			Object pack = bridge.getActiveShaderPackName() != null
				? bridge.getActiveShaderPackName()
				: Component.translatable("butter.vulkan.status.pack_default_name");
			return Component.translatable("butter.vulkan.status.active", name, pack, mode.name());
		}
		if (bridge != null) {
			String name = bridge.getDisplayName() != null ? bridge.getDisplayName() : bridge.getBackendId();
			return Component.translatable("butter.vulkan.status.registered_no_pack", name, mode.name());
		}
		return Component.translatable("butter.vulkan.status.none", mode.name());
	}
}
