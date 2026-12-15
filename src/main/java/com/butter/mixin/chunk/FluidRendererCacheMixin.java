package com.butter.mixin.chunk;

import com.butter.opt.chunk.PrimitiveCubeAoMesher;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Reuses thread-local primitive fluid light coordinates in {@link FluidRenderer#getLightCoords}
 * to eliminate repeated neighbor light lookups per fluid vertex during section compilation.
 */
@Mixin(value = FluidRenderer.class, priority = 1150)
public class FluidRendererCacheMixin {
	@Inject(method = "getLightCoords", at = @At("HEAD"), cancellable = true)
	private void butter$fastFluidLightCoordsHead(
		BlockAndTintGetter getter,
		BlockPos pos,
		CallbackInfoReturnable<Integer> cir
	) {
		try {
			int cached = PrimitiveCubeAoMesher.getInstance().getCachedFluidLightCoords(pos);
			if (cached != PrimitiveCubeAoMesher.LIGHT_UNSET) {
				cir.setReturnValue(cached);
			}
		} catch (Throwable t) {
			PrimitiveCubeAoMesher.getInstance().tripFallback("FluidRendererCacheMixin.getLightCoords.head", t);
		}
	}

	@Inject(method = "getLightCoords", at = @At("RETURN"))
	private void butter$fastFluidLightCoordsReturn(
		BlockAndTintGetter getter,
		BlockPos pos,
		CallbackInfoReturnable<Integer> cir
	) {
		try {
			PrimitiveCubeAoMesher.getInstance().putCachedFluidLightCoords(pos, cir.getReturnValueI());
		} catch (Throwable t) {
			PrimitiveCubeAoMesher.getInstance().tripFallback("FluidRendererCacheMixin.getLightCoords.return", t);
		}
	}
}
