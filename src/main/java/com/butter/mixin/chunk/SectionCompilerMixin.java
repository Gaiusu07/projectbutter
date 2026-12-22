package com.butter.mixin.chunk;

import com.butter.core.ButterClientMod;
import com.butter.metrics.ButterDiagnostics;
import com.butter.opt.chunk.cache.SectionMeshCache;
import com.butter.opt.chunk.mesh.ButterTerrainMesher;
import com.butter.opt.chunk.mesh.QuadFacingSorter;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Replaces vanilla {@link SectionCompiler#compile} with Butter's contiguous 18x18x18
 * {@code ButterSectionSlice} mesher, primitive AO/lighting, and compact vertex encoding
 * while retaining automatic vanilla fallback on error.
 */
@Mixin(value = SectionCompiler.class, priority = 1100)
public class SectionCompilerMixin {
	@Shadow
	@Final
	private boolean ambientOcclusion;

	@Shadow
	@Final
	private boolean cutoutLeaves;

	@Shadow
	@Final
	private BlockStateModelSet blockModelSet;

	@Shadow
	@Final
	private FluidStateModelSet fluidModelSet;

	@Shadow
	@Final
	private BlockColors blockColors;

	@Unique
	private static final ThreadLocal<Boolean> BUTTER_ACTIVE_REPLACEMENT = ThreadLocal.withInitial(() -> Boolean.FALSE);

	@Inject(method = "compile", at = @At("HEAD"), cancellable = true)
	private void butter$onCompileHead(
		SectionPos sectionPos,
		RenderSectionRegion region,
		VertexSorting vertexSorting,
		SectionBufferBuilderPack pack,
		CallbackInfoReturnable<SectionCompiler.Results> cir
	) {
		ButterTerrainMesher mesher = ButterTerrainMesher.getInstance();
		com.butter.metrics.SectionBuildTracker.onBuild(sectionPos.asLong());
		if (mesher.isFullMesherEnabled()) {
			try {
				SectionCompiler.Results butterResults = mesher.compileSection(
					sectionPos,
					region,
					vertexSorting,
					pack,
					ambientOcclusion,
					cutoutLeaves,
					blockModelSet,
					fluidModelSet,
					blockColors
				);
				if (butterResults != null) {
					SectionMeshCache cache = SectionMeshCache.getInstance();
					if (!cache.isReused()) {
						QuadFacingSorter.applyToResults(butterResults);
						com.butter.opt.visibility.occlusion.SectionGeometryBounds.compute(butterResults);
						cache.keepSortedLayer(butterResults);
					}
					com.butter.opt.chunk.vertex.CompactTerrainCodec.encodeResults(butterResults);
					cache.finish(butterResults);
					BUTTER_ACTIVE_REPLACEMENT.set(Boolean.TRUE);
					cir.setReturnValue(butterResults);
					return;
				}
			} catch (Throwable t) {
				mesher.tripFallback("SectionCompilerMixin.compile", t);
			}
		}

		BUTTER_ACTIVE_REPLACEMENT.set(Boolean.FALSE);
		ButterDiagnostics.getInstance().recordVanillaCompilerFallback();
		try {
			mesher.beginSectionCompile(sectionPos, region);
		} catch (Throwable t) {
			ButterDiagnostics.getInstance().recordFallback();
			ButterClientMod.LOGGER.warn("[Butter] SectionCompiler compile head fallback triggered.", t);
		}
	}

	@Inject(method = "compile", at = @At("RETURN"))
	private void butter$onCompileReturn(
		SectionPos sectionPos,
		RenderSectionRegion region,
		VertexSorting vertexSorting,
		SectionBufferBuilderPack pack,
		CallbackInfoReturnable<SectionCompiler.Results> cir
	) {
		if (Boolean.TRUE.equals(BUTTER_ACTIVE_REPLACEMENT.get())) {
			BUTTER_ACTIVE_REPLACEMENT.set(Boolean.FALSE);
			return;
		}
		QuadFacingSorter.applyToResults(cir.getReturnValue());
		com.butter.opt.visibility.occlusion.SectionGeometryBounds.compute(cir.getReturnValue());
		com.butter.opt.chunk.vertex.CompactTerrainCodec.encodeResults(cir.getReturnValue());
		try {
			ButterTerrainMesher.getInstance().endSectionCompile(sectionPos, cir.getReturnValue());
		} catch (Throwable t) {
			ButterDiagnostics.getInstance().recordFallback();
			ButterClientMod.LOGGER.warn("[Butter] SectionCompiler compile return fallback triggered.", t);
		} finally {
			ButterTerrainMesher.getInstance().cleanupThreadContext();
		}
	}
}
