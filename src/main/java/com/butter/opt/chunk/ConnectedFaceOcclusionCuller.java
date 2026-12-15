package com.butter.opt.chunk;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.ShaderPipelineHints;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.opt.chunk.mesh.ButterSectionSlice;
import com.butter.opt.modpack.ModCompatDetector;
import com.butter.opt.modpack.ModelStateInterner;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Conservatively omits connected block faces during meshing when both the source block and
 * the adjacent neighbor in {@code direction} are simple, full-cube opaque solid blocks with
 * complete face occlusion.
 * <p>
 * Transparent, translucent, partial-shape, block-entity, fluid, or custom modded
 * ({@code FabricBakedModel} / Indigo) blocks are never culled here.
 */
public final class ConnectedFaceOcclusionCuller {
	private static final ConnectedFaceOcclusionCuller INSTANCE = new ConnectedFaceOcclusionCuller();
	private static final int[] OPPOSITE_ORDINALS = new int[Direction.values().length];

	static {
		Direction[] dirs = Direction.values();
		for (int i = 0; i < dirs.length; i++) {
			OPPOSITE_ORDINALS[i] = dirs[i].getOpposite().ordinal();
		}
	}

	private final ThreadLocal<ThreadFaceState> threadState =
		ThreadLocal.withInitial(ThreadFaceState::new);
	private final AtomicBoolean fallbackTripped = new AtomicBoolean(false);
	private final AtomicLong totalOmittedFaces = new AtomicLong(0L);

	private ConnectedFaceOcclusionCuller() {
		ButterConfigManager.addListener(ignored -> fallbackTripped.set(false));
	}

	public static ConnectedFaceOcclusionCuller getInstance() {
		return INSTANCE;
	}

	public boolean isEnabled() {
		if (fallbackTripped.get() || ModCompatDetector.getInstance().shouldYieldTerrainRendererToExternal()) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled
			|| !config.vulkanChunk.vulkanPipelineEnabled
			|| !config.vulkanChunk.omitOccludedConnectedFaces) {
			return false;
		}
		ShaderPipelineHints hints = ButterVulkanApi.getInstance().getActivePipelineHints();
		return !hints.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.OCCLUDED_CONNECTED_FACE_CULLING);
	}

	public String getDisableReason() {
		if (fallbackTripped.get()) {
			return "fallback_tripped";
		}
		String yieldReason = ModCompatDetector.getInstance().getTerrainYieldReason();
		if (yieldReason != null) {
			return "compat:" + yieldReason;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled) {
			return "mod_disabled";
		}
		if (!config.vulkanChunk.vulkanPipelineEnabled) {
			return "vulkan_pipeline_off";
		}
		if (!config.vulkanChunk.omitOccludedConnectedFaces) {
			return "omit_faces_off";
		}
		ShaderPipelineHints hints = ButterVulkanApi.getInstance().getActivePipelineHints();
		if (hints.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.OCCLUDED_CONNECTED_FACE_CULLING)) {
			return "shader_hint_off";
		}
		return null;
	}

	public void beginSection() {
		ThreadFaceState faceState = threadState.get();
		faceState.sectionScoped = true;
		faceState.active = isEnabled();
		faceState.localOmittedFaces = 0;
	}

	public void endSection() {
		ThreadFaceState faceState = threadState.get();
		if (faceState.localOmittedFaces > 0) {
			totalOmittedFaces.addAndGet(faceState.localOmittedFaces);
			faceState.localOmittedFaces = 0;
		}
		faceState.sectionScoped = false;
		faceState.active = false;
	}

	/**
	 * Fast flat-array face occlusion check operating directly over {@link ButterSectionSlice}
	 * using cached {@link ModelStateInterner#getOrComputeOcclusionFlags} without allocating
	 * {@link BlockPos} or probing {@code ClientLevel}.
	 */
	public boolean shouldOmitFaceFast(ButterSectionSlice slice, int centerIdx, BlockState state, int dirOrd) {
		ThreadFaceState faceState = threadState.get();
		if (faceState.sectionScoped ? (!faceState.active || fallbackTripped.get()) : !isEnabled()) {
			return false;
		}
		if (slice == null || state == null) {
			return false;
		}
		ModelStateInterner interner = ModelStateInterner.getInstance();
		byte stateFlags = interner.getOrComputeOcclusionFlags(state);
		if (!state.canOcclude()
			|| !state.getFluidState().isEmpty()
			|| !ModelStateInterner.hasFullFaceOcclusion(stateFlags, dirOrd)) {
			return false;
		}
		int oppOrd = OPPOSITE_ORDINALS[dirOrd];
		BlockState neighbor = slice.blockStates[centerIdx + ButterSectionSlice.NEIGHBOR_STRIDES[dirOrd]];
		if (neighbor == null) {
			return false;
		}
		if (neighbor == state) {
			if ((stateFlags & (ModelStateInterner.FLAG_SIMPLE_OPAQUE_CUBE | ModelStateInterner.FLAG_FULL_SOLID_CUBE)) != 0
				&& ModelStateInterner.hasFullFaceOcclusion(stateFlags, oppOrd)) {
				if (faceState.sectionScoped) {
					faceState.localOmittedFaces++;
				} else {
					totalOmittedFaces.incrementAndGet();
				}
				return true;
			}
			return false;
		}
		byte neighborFlags = interner.getOrComputeOcclusionFlags(neighbor);
		if ((neighborFlags & (ModelStateInterner.FLAG_SIMPLE_OPAQUE_CUBE | ModelStateInterner.FLAG_FULL_SOLID_CUBE)) != 0
			&& ModelStateInterner.hasFullFaceOcclusion(neighborFlags, oppOrd)) {
			if (faceState.sectionScoped) {
				faceState.localOmittedFaces++;
			} else {
				totalOmittedFaces.incrementAndGet();
			}
			return true;
		}
		return false;
	}

	/**
	 * Returns {@code true} only when the neighbor touching {@code direction} completely covers
	 * this face with an opaque static cube, leaving modded custom models and transparencies untouched.
	 */
	public boolean shouldOmitFace(
		BlockAndTintGetter getter,
		BlockState state,
		Direction direction,
		BlockPos neighborPos
	) {
		ThreadFaceState faceState = threadState.get();
		boolean scoped = faceState.sectionScoped;
		if ((scoped ? (!faceState.active || fallbackTripped.get()) : !isEnabled())
			|| getter == null
			|| state == null
			|| direction == null
			|| neighborPos == null) {
			return false;
		}
		if (!PrimitiveCubeAoMesher.isSimpleOpaqueCube(state)) {
			return false;
		}
		try {
			BlockState neighbor = getter.getBlockState(neighborPos);
			if (neighbor == null || !PrimitiveCubeAoMesher.isSimpleOpaqueCube(neighbor)) {
				return false;
			}
			if (!neighbor.isCollisionShapeFullBlock(getter, neighborPos)) {
				return false;
			}
			if (!Block.isShapeFullBlock(neighbor.getFaceOcclusionShape(direction.getOpposite()))) {
				return false;
			}
			if (scoped) {
				faceState.localOmittedFaces++;
			} else {
				totalOmittedFaces.incrementAndGet();
			}
			return true;
		} catch (Throwable t) {
			tripFallback("shouldOmitFace", t);
			return false;
		}
	}

	public void tripFallback(String stage, Throwable error) {
		if (fallbackTripped.compareAndSet(false, true)) {
			com.butter.metrics.ButterDiagnostics.getInstance().recordFallback();
			ButterClientMod.LOGGER.warn(
				"[Butter] ConnectedFaceOcclusionCuller tripped safe vanilla fallback at {}: {}",
				stage,
				error != null ? error.getMessage() : "unknown error",
				error
			);
		}
	}

	public void reset() {
		fallbackTripped.set(false);
		endSection();
	}

	public int drainSectionOmittedFaces() {
		ThreadFaceState faceState = threadState.get();
		int count = faceState.localOmittedFaces;
		if (count > 0) {
			totalOmittedFaces.addAndGet(count);
			faceState.localOmittedFaces = 0;
		}
		return count;
	}

	public long getTotalOmittedFaces() {
		return totalOmittedFaces.get();
	}

	private static final class ThreadFaceState {
		private boolean sectionScoped = false;
		private boolean active = false;
		private int localOmittedFaces = 0;
	}
}
