package com.butter.mixin.server.sleep;

import com.butter.opt.server.BlockEntitySleep;
import com.butter.opt.server.SleepingTicker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The chunk's ticker wrapper skips its tick while asleep; rebinding it (block-state change) wakes it. */
@Mixin(targets = "net.minecraft.world.level.chunk.LevelChunk$RebindableTickingBlockEntityWrapper")
public class TickerWrapperSleepMixin implements SleepingTicker {
	@Unique
	private boolean butter$sleeping;

	@Override
	public void butter$sleep() {
		this.butter$sleeping = true;
	}

	@Override
	public void butter$wake() {
		this.butter$sleeping = false;
	}

	@Override
	public boolean butter$isSleeping() {
		return this.butter$sleeping;
	}

	@Inject(method = "tick", at = @At("HEAD"), cancellable = true)
	private void butter$skipWhileAsleep(CallbackInfo ci) {
		if (this.butter$sleeping) {
			if (BlockEntitySleep.isEnabled()) {
				BlockEntitySleep.skippedTick();
				ci.cancel();
			} else {
				this.butter$sleeping = false;
			}
		}
	}

	@Inject(method = "rebind", at = @At("HEAD"))
	private void butter$wakeOnRebind(CallbackInfo ci) {
		this.butter$sleeping = false;
	}
}
