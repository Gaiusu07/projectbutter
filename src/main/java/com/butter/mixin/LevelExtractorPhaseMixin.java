package com.butter.mixin;

import com.butter.metrics.ButterMetrics;
import com.butter.metrics.FramePhase;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.WorldBorderRenderer;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.state.level.ParticlesRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.client.renderer.state.level.WorldBorderRenderState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Times entity and block entity extraction (detail phases inside {@link FramePhase#EXTRACT}).
 */
@Mixin(value = LevelExtractor.class, priority = 500)
public class LevelExtractorPhaseMixin {
	@WrapMethod(method = "extractVisibleEntities", require = 0)
	private void butter$timeEntities(
		Camera camera,
		Frustum frustum,
		DeltaTracker deltaTracker,
		LevelRenderState state,
		Operation<Void> original
	) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(camera, frustum, deltaTracker, state);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.ENTITY_EXTRACT, t);
		}
	}

	@WrapMethod(method = "extractVisibleBlockEntities", require = 0)
	private void butter$timeBlockEntities(Camera camera, float partialTick, LevelRenderState state, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(camera, partialTick, state);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.BLOCK_ENTITY_EXTRACT, t);
		}
	}

	@WrapMethod(method = "extract", require = 0)
	private void butter$timeLevelExtract(DeltaTracker deltaTracker, Camera camera, float partialTick, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(deltaTracker, camera, partialTick);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.EXTRACT_LEVEL, t);
		}
	}

	@WrapMethod(method = "applyFrustum", require = 0)
	private void butter$timeApplyFrustum(Frustum frustum, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(frustum);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.EXTRACT_FRUSTUM, t);
		}
	}

	@WrapOperation(
		method = "extract",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/RenderRegionCache;createRegion(Lnet/minecraft/client/multiplayer/ClientLevel;J)Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;"),
		require = 0
	)
	private RenderSectionRegion butter$timeCreateRegion(RenderRegionCache cache, ClientLevel level, long sectionNode, Operation<RenderSectionRegion> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			return original.call(cache, level, sectionNode);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.EXTRACT_SECTION_REGIONS, t);
		}
	}

	@WrapOperation(
		method = "extract",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/particle/ParticleEngine;extract(Lnet/minecraft/client/renderer/state/level/ParticlesRenderState;Lnet/minecraft/client/renderer/culling/Frustum;Lnet/minecraft/client/Camera;F)V"),
		require = 0
	)
	private void butter$timeParticleExtract(ParticleEngine engine, ParticlesRenderState state, Frustum frustum, Camera camera, float partialTick, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(engine, state, frustum, camera, partialTick);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.EXTRACT_PARTICLES, t);
		}
	}

	@WrapOperation(
		method = "extract",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/WeatherEffectRenderer;extractRenderState(Lnet/minecraft/client/multiplayer/ClientLevel;FLnet/minecraft/world/phys/Vec3;Lnet/minecraft/client/renderer/state/level/WeatherRenderState;)V"),
		require = 0
	)
	private void butter$timeWeatherExtract(WeatherEffectRenderer renderer, ClientLevel level, float partialTick, Vec3 cam, WeatherRenderState state, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(renderer, level, partialTick, cam, state);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.EXTRACT_ENVIRONMENT, t);
		}
	}

	@WrapOperation(
		method = "extract",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/SkyRenderer;extractRenderState(Lnet/minecraft/client/multiplayer/ClientLevel;FLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/state/level/SkyRenderState;)V"),
		require = 0
	)
	private void butter$timeSkyExtract(SkyRenderer renderer, ClientLevel level, float partialTick, Camera camera, SkyRenderState state, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(renderer, level, partialTick, camera, state);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.EXTRACT_ENVIRONMENT, t);
		}
	}

	@WrapOperation(
		method = "extract",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/WorldBorderRenderer;extract(Lnet/minecraft/world/level/border/WorldBorder;FLnet/minecraft/world/phys/Vec3;DLnet/minecraft/client/renderer/state/level/WorldBorderRenderState;)V"),
		require = 0
	)
	private void butter$timeBorderExtract(
		WorldBorderRenderer renderer,
		WorldBorder border,
		float partialTick,
		Vec3 cam,
		double distance,
		WorldBorderRenderState state,
		Operation<Void> original
	) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(renderer, border, partialTick, cam, distance, state);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.EXTRACT_ENVIRONMENT, t);
		}
	}
}
