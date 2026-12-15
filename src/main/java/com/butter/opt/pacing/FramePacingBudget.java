package com.butter.opt.pacing;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.ShaderPipelineHints;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.learning.WorldPatternLearner;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/**
 * Dynamic nanosecond frame-budget controller.
 * <p>
 * Tracks elapsed time within the current frame and reserves estimated GPU/CPU overhead
 * when a Vulkan shader pack is active via {@link ButterVulkanApi}. When the frame budget
 * is exceeded, non-critical visual work (distant chunk rebuilds and cosmetic particles)
 * is deferred to keep frametime spikes in check.
 */
public final class FramePacingBudget {
	private static final double DISTANT_CHUNK_THRESHOLD_SQ = 48.0 * 48.0;
	private static final FramePacingBudget INSTANCE = new FramePacingBudget();

	private volatile long frameStartNanos = System.nanoTime();
	private volatile long frameNumber = 0L;
	private volatile double lastFrameMs = 0.0;
	private volatile double smoothedFrameMs = 16.6;
	private volatile int deferredChunksThisFrame = 0;
	private volatile int deferredParticlesThisFrame = 0;
	private volatile long meshUploadNanosThisFrame = 0L;
	private volatile int meshUploadPassesThisFrame = 0;

	private volatile boolean cachedEnabled = true;
	private volatile long cachedEffectiveBudgetNanos = 16_600_000L;
	private volatile long cachedChunkBudgetNanos = 5_810_000L;
	private volatile long cachedMaxMeshUploadNanos = 8_000_000L;

	private FramePacingBudget() {
	}

	public static FramePacingBudget getInstance() {
		return INSTANCE;
	}

	public void beginFrame() {
		beginFrame(System.nanoTime());
	}

	public void beginFrame(long startNanos) {
		frameStartNanos = startNanos;
		frameNumber++;
		deferredChunksThisFrame = 0;
		deferredParticlesThisFrame = 0;
		meshUploadNanosThisFrame = 0L;
		meshUploadPassesThisFrame = 0;

		ButterConfig config = ButterConfigManager.get();
		ShaderPipelineHints hints = ButterVulkanApi.getInstance().getActivePipelineHints();
		cachedEnabled = config.general.modEnabled
			&& config.pacing.adaptiveFramePacing
			&& !hints.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.ADAPTIVE_FRAME_PACING);

		double effectiveMs = Math.max(2.0, config.pacing.targetFrameTimeMs - getEstimatedShaderOverheadMs());
		long effectiveNanos = (long) (effectiveMs * 1_000_000.0);
		cachedEffectiveBudgetNanos = effectiveNanos;

		double ratio = Math.max(0.10, Math.min(0.70, config.pacing.chunkBudgetPercent / 100.0));
		cachedChunkBudgetNanos = (long) (effectiveNanos * ratio);

		double maxUploadMs = Math.max(2.0, Math.min(16.0, config.pacing.maxMeshUploadMsPerFrame));
		cachedMaxMeshUploadNanos = (long) (maxUploadMs * 1_000_000.0);
	}

	public void endFrame(long durationNanos) {
		double ms = Math.max(0.01, durationNanos / 1_000_000.0);
		lastFrameMs = ms;
		smoothedFrameMs = smoothedFrameMs * 0.85 + ms * 0.15;
	}

	public boolean isEnabled() {
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled || !config.pacing.adaptiveFramePacing) {
			return false;
		}
		ShaderPipelineHints hints = ButterVulkanApi.getInstance().getActivePipelineHints();
		return !hints.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.ADAPTIVE_FRAME_PACING);
	}

	/**
	 * Estimates frame budget consumed by an active external Vulkan shader pack's
	 * post-processing and shadow passes so CPU tasks yield earlier.
	 */
	public double getEstimatedShaderOverheadMs() {
		if (!ButterVulkanApi.isShaderBackendActive()) {
			return 0.0;
		}
		ShaderPipelineHints hints = ButterVulkanApi.getInstance().getActivePipelineHints();
		double postProcessReserveMs = 1.5;
		double shadowReserveMs = 0.0;
		if (hints.requiresShadowPass()) {
			shadowReserveMs = 2.0 + Math.min(2.5, hints.maxShadowDistanceBlocks() / 128.0);
		}
		return postProcessReserveMs + shadowReserveMs;
	}

	public long getEffectiveFrameBudgetNanos() {
		ButterConfig config = ButterConfigManager.get();
		double effectiveMs = Math.max(2.0, config.pacing.targetFrameTimeMs - getEstimatedShaderOverheadMs());
		return (long) (effectiveMs * 1_000_000.0);
	}

	public long getChunkBudgetNanos() {
		ButterConfig config = ButterConfigManager.get();
		double ratio = Math.max(0.10, Math.min(0.70, config.pacing.chunkBudgetPercent / 100.0));
		return (long) (getEffectiveFrameBudgetNanos() * ratio);
	}

	public long getElapsedFrameNanos() {
		return Math.max(0L, System.nanoTime() - frameStartNanos);
	}

	public boolean isOverFrameBudget() {
		return cachedEnabled && getElapsedFrameNanos() > cachedEffectiveBudgetNanos;
	}

	public void recordMeshUploadNanos(long elapsedNanos) {
		if (elapsedNanos > 0L) {
			meshUploadNanosThisFrame += elapsedNanos;
		}
		meshUploadPassesThisFrame++;
	}

	public long getMaxMeshUploadNanos() {
		double maxMs = Math.max(2.0, Math.min(16.0, ButterConfigManager.get().pacing.maxMeshUploadMsPerFrame));
		return (long) (maxMs * 1_000_000.0);
	}

	public long getMeshUploadNanosThisFrame() {
		return meshUploadNanosThisFrame;
	}

	public boolean isMeshUploadBudgetExceeded() {
		return cachedEnabled
			&& meshUploadPassesThisFrame > 0
			&& meshUploadNanosThisFrame >= cachedMaxMeshUploadNanos;
	}

	/**
	 * Returns {@code true} when a distant chunk rebuild can be safely deferred to the next frame
	 * because the chunk/frame budget is already saturated.
	 */
	public boolean shouldDeferDistantChunk(BlockPos renderOrigin, Vec3 cameraPos) {
		if (!cachedEnabled || renderOrigin == null || cameraPos == null) {
			return false;
		}
		if (meshUploadPassesThisFrame > 0 && meshUploadNanosThisFrame >= cachedMaxMeshUploadNanos) {
			deferredChunksThisFrame++;
			return true;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.vulkanChunk.deferDistantChunkMeshing) {
			return false;
		}
		if (renderOrigin.distToCenterSqr(cameraPos) <= DISTANT_CHUNK_THRESHOLD_SQ) {
			return false;
		}
		if (getElapsedFrameNanos() > cachedChunkBudgetNanos) {
			deferredChunksThisFrame++;
			return true;
		}
		return false;
	}

	/**
	 * Returns {@code true} when cosmetic particle spawning should be deferred because the
	 * current frame has exceeded its effective budget.
	 */
	public boolean shouldDeferCosmeticParticle() {
		if (!cachedEnabled) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.pacing.deferCosmeticParticlesOverBudget) {
			return false;
		}
		double multiplier = WorldPatternLearner.getInstance()
			.getActiveAdjustments()
			.resolveParticleBudgetMultiplier();
		long effectiveNanos = (long) (cachedEffectiveBudgetNanos * multiplier);
		if (getElapsedFrameNanos() <= effectiveNanos) {
			return false;
		}
		deferredParticlesThisFrame++;
		return true;
	}

	public long getFrameNumber() {
		return frameNumber;
	}

	public double getLastFrameMs() {
		return lastFrameMs;
	}

	public double getSmoothedFrameMs() {
		return smoothedFrameMs;
	}

	public int getDeferredChunksThisFrame() {
		return deferredChunksThisFrame;
	}

	public int getDeferredParticlesThisFrame() {
		return deferredParticlesThisFrame;
	}
}
