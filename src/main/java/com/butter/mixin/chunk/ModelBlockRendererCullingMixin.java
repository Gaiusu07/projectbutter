package com.butter.mixin.chunk;

import com.butter.opt.chunk.BelowFeetSelectiveMesher;
import com.butter.opt.chunk.ConnectedFaceOcclusionCuller;
import com.butter.opt.chunk.mesh.ButterTerrainMesher;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Intercepts block tessellation and face-visibility culling in {@link ModelBlockRenderer}
 * through {@link ButterTerrainMesher} while preserving Indigo/custom mod models.
 */
@Mixin(value = ModelBlockRenderer.class, priority = 1150)
public class ModelBlockRendererCullingMixin {
	@Inject(method = "tesselateBlock", at = @At("HEAD"), cancellable = true)
	private void butter$onTesselateBlockHead(
		BlockQuadOutput quadOutput,
		float x,
		float y,
		float z,
		BlockAndTintGetter getter,
		BlockPos pos,
		BlockState state,
		BlockStateModel model,
		long seed,
		CallbackInfo ci
	) {
		try {
			if (ButterTerrainMesher.getInstance().shouldSkipBlock(getter, pos, state)) {
				ci.cancel();
			}
		} catch (Throwable t) {
			BelowFeetSelectiveMesher.getInstance().tripFallback("ModelBlockRenderer.tesselateBlock", t);
		}
	}

	@Inject(method = "shouldRenderFace", at = @At("HEAD"), cancellable = true)
	private void butter$onShouldRenderFaceHead(
		BlockAndTintGetter getter,
		BlockState state,
		Direction direction,
		BlockPos neighborPos,
		CallbackInfoReturnable<Boolean> cir
	) {
		try {
			if (ButterTerrainMesher.getInstance().shouldOmitFace(getter, state, direction, neighborPos)) {
				cir.setReturnValue(false);
			}
		} catch (Throwable t) {
			ConnectedFaceOcclusionCuller.getInstance().tripFallback("ModelBlockRenderer.shouldRenderFace", t);
		}
	}
}
