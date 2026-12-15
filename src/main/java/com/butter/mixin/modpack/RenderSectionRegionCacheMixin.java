package com.butter.mixin.modpack;

import com.butter.core.ButterClientMod;
import com.butter.metrics.ButterDiagnostics;
import com.butter.opt.chunk.mesh.ButterSectionSlice;
import com.butter.opt.modpack.SectionBiomeLightCache;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Provides per-section spatial caching of biome color tint and smooth-lighting light
 * queries during {@link RenderSectionRegion} chunk meshing.
 */
@Mixin(value = RenderSectionRegion.class, priority = 1100)
public abstract class RenderSectionRegionCacheMixin implements BlockAndTintGetter {
	@Shadow
	@Final
	private int minSectionX;

	@Shadow
	@Final
	private int minSectionY;

	@Shadow
	@Final
	private int minSectionZ;

	@Unique
	private volatile SectionBiomeLightCache butter$biomeLightCache;

	@Unique
	private SectionBiomeLightCache butter$getCache() {
		SectionBiomeLightCache cache = butter$biomeLightCache;
		if (cache == null) {
			cache = new SectionBiomeLightCache(minSectionX, minSectionY, minSectionZ);
			butter$biomeLightCache = cache;
		}
		return cache;
	}

	@Inject(method = "getBlockState", at = @At("HEAD"), cancellable = true)
	private void butter$onGetBlockStateHead(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
		if (pos == null || !SectionBiomeLightCache.isThreadSliceActive()) {
			return;
		}
		try {
			ButterSectionSlice slice = SectionBiomeLightCache.getActiveThreadSlice();
			if (slice != null) {
				int idx = slice.index(pos.getX(), pos.getY(), pos.getZ());
				if (idx >= 0) {
					BlockState cached = slice.blockStates[idx];
					if (cached != null) {
						SectionBiomeLightCache.recordThreadSliceHit();
						cir.setReturnValue(cached);
						return;
					}
				}
			}
			BlockState cached = butter$getCache().getCachedBlockState(pos);
			if (cached != null) {
				cir.setReturnValue(cached);
			}
		} catch (Throwable t) {
			ButterDiagnostics.getInstance().recordFallback();
			ButterClientMod.LOGGER.warn("[Butter] Contiguous block slice lookup fallback triggered.", t);
		}
	}

	@Inject(method = "getBlockState", at = @At("RETURN"))
	private void butter$onGetBlockStateReturn(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
		if (pos == null || !SectionBiomeLightCache.isThreadSliceActive()) {
			return;
		}
		try {
			butter$getCache().putCachedBlockState(pos, cir.getReturnValue());
		} catch (Throwable t) {
			ButterDiagnostics.getInstance().recordFallback();
			ButterClientMod.LOGGER.warn("[Butter] Contiguous block slice store fallback triggered.", t);
		}
	}

	@Inject(method = "getFluidState", at = @At("HEAD"), cancellable = true)
	private void butter$onGetFluidStateHead(BlockPos pos, CallbackInfoReturnable<FluidState> cir) {
		if (pos == null || !SectionBiomeLightCache.isThreadSliceActive()) {
			return;
		}
		try {
			ButterSectionSlice slice = SectionBiomeLightCache.getActiveThreadSlice();
			if (slice != null) {
				int idx = slice.index(pos.getX(), pos.getY(), pos.getZ());
				if (idx >= 0) {
					FluidState fluid = slice.fluidStates[idx];
					if (fluid != null) {
						SectionBiomeLightCache.recordThreadSliceHit();
						cir.setReturnValue(fluid);
						return;
					}
				}
			}
			BlockState cached = butter$getCache().getCachedBlockState(pos);
			if (cached != null) {
				cir.setReturnValue(cached.getFluidState());
			}
		} catch (Throwable t) {
			ButterDiagnostics.getInstance().recordFallback();
			ButterClientMod.LOGGER.warn("[Butter] Contiguous fluid slice lookup fallback triggered.", t);
		}
	}

	@Inject(method = "getBlockTint", at = @At("HEAD"), cancellable = true)
	private void butter$onGetBlockTintHead(
		BlockPos pos,
		ColorResolver resolver,
		CallbackInfoReturnable<Integer> cir
	) {
		if (pos == null || resolver == null || !SectionBiomeLightCache.isEnabled()) {
			return;
		}
		try {
			int cached = butter$getCache().getCachedTint(pos, resolver);
			if (cached != Integer.MIN_VALUE) {
				cir.setReturnValue(cached);
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Biome tint cache lookup fallback triggered.", t);
		}
	}

	@Inject(method = "getBlockTint", at = @At("RETURN"))
	private void butter$onGetBlockTintReturn(
		BlockPos pos,
		ColorResolver resolver,
		CallbackInfoReturnable<Integer> cir
	) {
		if (pos == null || resolver == null || !SectionBiomeLightCache.isEnabled()) {
			return;
		}
		try {
			butter$getCache().putCachedTint(pos, resolver, cir.getReturnValueI());
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Biome tint cache store fallback triggered.", t);
		}
	}

	@Override
	public int getBrightness(LightLayer layer, BlockPos pos) {
		if (layer == null || pos == null || !SectionBiomeLightCache.isEnabled()) {
			return BlockAndTintGetter.super.getBrightness(layer, pos);
		}
		try {
			SectionBiomeLightCache cache = butter$getCache();
			int cached = cache.getCachedLight(layer, pos);
			if (cached >= 0) {
				return cached;
			}
			int computed = BlockAndTintGetter.super.getBrightness(layer, pos);
			cache.putCachedLight(layer, pos, computed);
			return computed;
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Light cache fallback triggered.", t);
			return BlockAndTintGetter.super.getBrightness(layer, pos);
		}
	}
}
