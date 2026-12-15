package com.butter.mixin.pacing;

import com.butter.opt.pacing.AnimateTickBudget;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Applies {@link AnimateTickBudget} to the ambient block sampling in {@code ClientLevel.animateTick}.
 */
@Mixin(ClientLevel.class)
public class ClientLevelAnimateTickBudgetMixin {
	@Inject(method = "animateTick", at = @At("HEAD"))
	private void butter$beginAnimateTick(int x, int y, int z, CallbackInfo ci) {
		AnimateTickBudget.getInstance().beginTick();
	}

	@Inject(method = "animateTick", at = @At("RETURN"))
	private void butter$endAnimateTick(int x, int y, int z, CallbackInfo ci) {
		AnimateTickBudget.getInstance().endTick();
	}

	@WrapOperation(
		method = "animateTick",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;doAnimateTick(IIIILnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/core/BlockPos$MutableBlockPos;)V"),
		require = 0
	)
	private void butter$budgetedSample(
		ClientLevel level,
		int x,
		int y,
		int z,
		int range,
		RandomSource random,
		Block markerTarget,
		BlockPos.MutableBlockPos pos,
		Operation<Void> original
	) {
		if (AnimateTickBudget.getInstance().shouldSample()) {
			original.call(level, x, y, z, range, random, markerTarget, pos);
		}
	}
}
