package com.butter.mixin.server.sleep;

import com.butter.opt.server.HopperSleep;
import com.butter.opt.server.SleepingHopper;
import com.butter.opt.server.SleepingTicker;
import com.butter.opt.server.SleepyBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Every block entity remembers its ticker wrapper and wakes on {@code setChanged()}. */
@Mixin(BlockEntity.class)
public class BlockEntitySleepMixin implements SleepyBlockEntity {
	@Unique
	private SleepingTicker butter$ticker;

	@Override
	public SleepingTicker butter$ticker() {
		return this.butter$ticker;
	}

	@Override
	public void butter$setTicker(SleepingTicker ticker) {
		this.butter$ticker = ticker;
	}

	@Inject(method = "setChanged()V", at = @At("RETURN"))
	private void butter$wakeOnChange(CallbackInfo ci) {
		butter$wake();
	}

	/** A removed hopper leaves the sleeping list ({@link HopperSleep}). */
	@Inject(method = "setRemoved()V", at = @At("RETURN"))
	private void butter$forgetSleepingHopper(CallbackInfo ci) {
		if ((Object) this instanceof SleepingHopper hopper) {
			hopper.butter$wake();
		}
	}
}
