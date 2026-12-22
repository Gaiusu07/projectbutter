package com.butter.mixin;

import com.butter.metrics.ButterMetrics;
import com.butter.metrics.EntityExtractProfiler;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Times each entity / block entity render-state extraction by type (see {@link EntityExtractProfiler}), during
 * {@code /butter bench} or with diagnostics on.
 */
@Mixin(value = LevelExtractor.class, priority = 400)
public class EntityExtractProfileMixin {
	@WrapOperation(
		method = "extractEntity",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;extractEntity(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;"
		),
		require = 0
	)
	private EntityRenderState butter$profileEntity(EntityRenderDispatcher dispatcher, Entity entity, float partialTick,
			Operation<EntityRenderState> original) {
		if (!ButterMetrics.getInstance().isSubsystemTimingActive()) {
			return original.call(dispatcher, entity, partialTick);
		}
		com.butter.metrics.FocusStackSampler sampler = com.butter.metrics.FocusStackSampler.getInstance();
		int prevFocus = entity instanceof net.minecraft.client.player.LocalPlayer
			? sampler.enter(com.butter.metrics.FocusStackSampler.PLAYER_EXTRACT) : -1;
		long t0 = System.nanoTime();
		try {
			return original.call(dispatcher, entity, partialTick);
		} finally {
			if (prevFocus >= 0) {
				sampler.exit(prevFocus);
			}
			long dt = System.nanoTime() - t0;
			EntityExtractProfiler.getInstance().record(
				entity.getType(), false, dt, entity
			);
		}
	}

	@WrapOperation(
		method = "extractVisibleBlockEntities",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher;tryExtractRenderState(Lnet/minecraft/world/level/block/entity/BlockEntity;FLnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;Z)Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;"
		),
		require = 0
	)
	private BlockEntityRenderState butter$profileBlockEntity(BlockEntityRenderDispatcher dispatcher, BlockEntity be,
			float partialTick, ModelFeatureRenderer.CrumblingOverlay crumbling, boolean flag,
			Operation<BlockEntityRenderState> original) {
		if (!ButterMetrics.getInstance().isSubsystemTimingActive()) {
			return original.call(dispatcher, be, partialTick, crumbling, flag);
		}
		long t0 = System.nanoTime();
		try {
			return original.call(dispatcher, be, partialTick, crumbling, flag);
		} finally {
			long dt = System.nanoTime() - t0;
			EntityExtractProfiler.getInstance().record(
				be.getType(), true, dt, be
			);
		}
	}
}
