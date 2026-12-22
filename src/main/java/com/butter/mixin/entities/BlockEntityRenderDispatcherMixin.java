package com.butter.mixin.entities;

import com.butter.core.ButterClientMod;
import com.butter.learning.WorldPatternLearner;
import com.butter.opt.entities.BlockEntityCuller;
import com.butter.opt.entities.WallCuller;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Applies safe distance, frustum and wall culling to {@link BlockEntityRenderDispatcher#tryExtractRenderState}
 * while preserving global/unlimited modded renderers and logical ticks.
 */
@Mixin(value = BlockEntityRenderDispatcher.class, priority = 950)
public abstract class BlockEntityRenderDispatcherMixin {
	@Shadow
	private Vec3 cameraPos;

	@Shadow
	public abstract <E extends BlockEntity, S extends BlockEntityRenderState> BlockEntityRenderer<E, S> getRenderer(E blockEntity);

	@Inject(method = "tryExtractRenderState", at = @At("HEAD"), cancellable = true)
	private <E extends BlockEntity, S extends BlockEntityRenderState> void butter$cullBlockEntity(
		E blockEntity,
		float partialTick,
		ModelFeatureRenderer.CrumblingOverlay breakProgress,
		boolean checkCorner,
		CallbackInfoReturnable<S> cir
	) {
		if (blockEntity == null) {
			return;
		}
		try {
			BlockEntityRenderer<E, S> renderer = this.getRenderer(blockEntity);
			if (BlockEntityCuller.getInstance().shouldSkipRender(blockEntity, renderer, this.cameraPos)
				|| renderer != null && WallCuller.getInstance().isHidden(blockEntity, renderer)) {
				cir.setReturnValue(null);
			} else {
				WorldPatternLearner.getInstance().recordVisibleBlockEntity();
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] BlockEntity culling fallback triggered.", t);
		}
	}
}
