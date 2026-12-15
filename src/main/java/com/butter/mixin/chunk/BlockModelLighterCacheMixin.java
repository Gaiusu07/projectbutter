package com.butter.mixin.chunk;

import com.butter.opt.chunk.PrimitiveCubeAoMesher;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockModelLighter;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Provides a thread-local flat primitive array fast path around {@link BlockModelLighter.Cache}
 * for simple opaque cubic blocks while preserving Indigo/vanilla behavior for all dynamic or
 * custom modded block models.
 */
@Mixin(value = BlockModelLighter.Cache.class, priority = 1150)
public class BlockModelLighterCacheMixin {
	@Inject(method = "getLightCoords", at = @At("HEAD"), cancellable = true)
	private void butter$fastGetLightCoordsHead(
		BlockState state,
		BlockAndTintGetter getter,
		BlockPos pos,
		CallbackInfoReturnable<Integer> cir
	) {
		try {
			int cached = PrimitiveCubeAoMesher.getInstance().getCachedLightCoords(state, pos);
			if (cached != PrimitiveCubeAoMesher.LIGHT_UNSET) {
				cir.setReturnValue(cached);
			}
		} catch (Throwable t) {
			PrimitiveCubeAoMesher.getInstance().tripFallback("BlockModelLighterCacheMixin.getLightCoords.head", t);
		}
	}

	@Inject(method = "getLightCoords", at = @At("RETURN"))
	private void butter$fastGetLightCoordsReturn(
		BlockState state,
		BlockAndTintGetter getter,
		BlockPos pos,
		CallbackInfoReturnable<Integer> cir
	) {
		try {
			PrimitiveCubeAoMesher.getInstance().putCachedLightCoords(state, pos, cir.getReturnValueI());
		} catch (Throwable t) {
			PrimitiveCubeAoMesher.getInstance().tripFallback("BlockModelLighterCacheMixin.getLightCoords.return", t);
		}
	}

	@Inject(method = "getShadeBrightness", at = @At("HEAD"), cancellable = true)
	private void butter$fastGetShadeBrightnessHead(
		BlockState state,
		BlockAndTintGetter getter,
		BlockPos pos,
		CallbackInfoReturnable<Float> cir
	) {
		try {
			float cached = PrimitiveCubeAoMesher.getInstance().getCachedShadeBrightness(state, pos);
			if (cached >= 0.0f) {
				cir.setReturnValue(cached);
			}
		} catch (Throwable t) {
			PrimitiveCubeAoMesher.getInstance().tripFallback("BlockModelLighterCacheMixin.getShadeBrightness.head", t);
		}
	}

	@Inject(method = "getShadeBrightness", at = @At("RETURN"))
	private void butter$fastGetShadeBrightnessReturn(
		BlockState state,
		BlockAndTintGetter getter,
		BlockPos pos,
		CallbackInfoReturnable<Float> cir
	) {
		try {
			PrimitiveCubeAoMesher.getInstance().putCachedShadeBrightness(state, pos, cir.getReturnValueF());
		} catch (Throwable t) {
			PrimitiveCubeAoMesher.getInstance().tripFallback("BlockModelLighterCacheMixin.getShadeBrightness.return", t);
		}
	}
}
