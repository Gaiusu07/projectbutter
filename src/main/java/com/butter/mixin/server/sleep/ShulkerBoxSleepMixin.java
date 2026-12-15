package com.butter.mixin.server.sleep;

import com.butter.opt.server.BlockEntitySleep;
import com.butter.opt.server.SleepyBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A closed shulker box whose lid has stopped moving sleeps until the next open/close event. */
@Mixin(ShulkerBoxBlockEntity.class)
public class ShulkerBoxSleepMixin {
	@Shadow
	private ShulkerBoxBlockEntity.AnimationStatus animationStatus;

	@Shadow
	private float progress;

	@Shadow
	private float progressOld;

	@Inject(method = "updateAnimation", at = @At("RETURN"))
	private void butter$sleepWhenClosed(Level level, BlockPos pos, BlockState state, CallbackInfo ci) {
		if (((Object) this).getClass() == ShulkerBoxBlockEntity.class
			&& this.animationStatus == ShulkerBoxBlockEntity.AnimationStatus.CLOSED
			&& this.progress == 0.0F && this.progressOld == 0.0F && BlockEntitySleep.isEnabled()) {
			((SleepyBlockEntity) (Object) this).butter$sleep();
		}
	}

	@Inject(method = "triggerEvent", at = @At("HEAD"))
	private void butter$wakeOnEvent(int id, int param, CallbackInfoReturnable<Boolean> cir) {
		((SleepyBlockEntity) (Object) this).butter$wake();
	}
}
