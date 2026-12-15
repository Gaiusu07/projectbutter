package com.butter.mixin.server.sleep;

import com.butter.opt.server.BlockEntitySleep;
import com.butter.opt.server.SleepyBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BrewingStandBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A brewing stand that is not brewing goes to sleep at the start of its tick; that tick still runs,
 * and if it takes fuel, starts a brew or changes anything it calls {@code setChanged}, which wakes it
 * again. Items put in or taken out also wake it.
 */
@Mixin(BrewingStandBlockEntity.class)
public class BrewingStandSleepMixin {
	@Shadow
	private int brewTime;

	@Inject(method = "serverTick", at = @At("HEAD"))
	private static void butter$sleepWhenIdle(ServerLevel level, BlockPos pos, BlockState state, BrewingStandBlockEntity stand, CallbackInfo ci) {
		if (stand.getClass() == BrewingStandBlockEntity.class
			&& ((BrewingStandSleepMixin) (Object) stand).brewTime == 0
			&& BlockEntitySleep.canSleepProcessing()) {
			((SleepyBlockEntity) stand).butter$sleep();
		}
	}

	@Inject(method = "serverTick", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/block/entity/BrewingStandBlockEntity;setChanged(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V"))
	private static void butter$wakeOnChange(ServerLevel level, BlockPos pos, BlockState state, BrewingStandBlockEntity stand, CallbackInfo ci) {
		((SleepyBlockEntity) stand).butter$wake();
	}

	@Inject(method = "loadAdditional", at = @At("RETURN"))
	private void butter$wakeOnLoad(ValueInput input, CallbackInfo ci) {
		((SleepyBlockEntity) (Object) this).butter$wake();
	}
}
