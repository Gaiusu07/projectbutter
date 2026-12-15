package com.butter.mixin.entities;

import com.butter.metrics.ModCostTracker;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;

/** Times each block entity's submit and charges it to the owning mod ({@link ModCostTracker}). */
@Mixin(BlockEntityRenderDispatcher.class)
public class BlockEntitySubmitCostMixin {
	@WrapMethod(method = "submit", require = 0)
	private <S extends BlockEntityRenderState> void butter$timeSubmit(
		S state,
		PoseStack poseStack,
		SubmitNodeCollector collector,
		CameraRenderState camera,
		Operation<Void> original
	) {
		long t0 = System.nanoTime();
		try {
			original.call(state, poseStack, collector, camera);
		} finally {
			if (state != null) {
				ModCostTracker tracker = ModCostTracker.getInstance();
				tracker.add(state.blockEntityType, ModCostTracker.BE_SUBMIT_NANOS, System.nanoTime() - t0);
				tracker.increment(state.blockEntityType, ModCostTracker.BE_SUBMITS);
			}
		}
	}
}
