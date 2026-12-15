package com.butter.mixin.server.sleep;

import com.butter.opt.server.BlockEntitySleep;
import com.butter.opt.server.SleepyBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Same as chests: a closed ender chest's lid stops animating, so it sleeps until opened. */
@Mixin(EnderChestBlockEntity.class)
public class EnderChestLidSleepMixin {
	@Inject(method = "lidAnimateTick", at = @At("RETURN"))
	private static void butter$sleepWhenClosed(Level level, BlockPos pos, BlockState state, EnderChestBlockEntity chest, CallbackInfo ci) {
		if (chest.getClass() == EnderChestBlockEntity.class
			&& chest.getOpenNess(0.0F) == 0.0F && chest.getOpenNess(1.0F) == 0.0F && BlockEntitySleep.isEnabled()) {
			((SleepyBlockEntity) chest).butter$sleep();
		}
	}

	@Inject(method = "triggerEvent", at = @At("HEAD"))
	private void butter$wakeOnEvent(int id, int param, CallbackInfoReturnable<Boolean> cir) {
		((SleepyBlockEntity) (Object) this).butter$wake();
	}
}
