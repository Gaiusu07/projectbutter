package com.butter.mixin.pacing;

import com.butter.opt.pacing.ClientLightBudget;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.Deque;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Spreads queued chunk light work over frames by time ({@link ClientLightBudget}) and times the client's light work. */
@Mixin(ClientLevel.class)
public abstract class ClientLightUpdateBudgetMixin {
	@Shadow
	@Final
	private Deque<Runnable> lightUpdateQueue;

	@Unique
	private long butter$pollNanos;

	/** Before the rebuild debounce, which may cancel this call: the light changes either way. */
	@Inject(method = "setBlocksDirty", at = @At("HEAD"))
	private void butter$blockChanged(BlockPos pos, BlockState oldState, BlockState newState, CallbackInfo ci) {
		ClientLightBudget.onBlockChanged();
	}

	@Inject(method = "pollLightUpdates", at = @At("HEAD"), cancellable = true, require = 0)
	private void butter$budgetedPoll(CallbackInfo ci) {
		long t0 = System.nanoTime();
		int size = this.lightUpdateQueue.size();
		if (!ClientLightBudget.isEnabled()) {
			this.butter$pollNanos = -t0;
			return;
		}
		ci.cancel();
		int count = ClientLightBudget.vanillaCount(size);
		int done = 0;
		boolean deferred = false;
		while (done < count) {
			Runnable update = this.lightUpdateQueue.poll();
			if (update == null) {
				break;
			}
			update.run();
			done++;
			if (done < count && ClientLightBudget.shouldStop(done, System.nanoTime() - t0, size)) {
				deferred = true;
				break;
			}
		}
		this.butter$pollNanos = System.nanoTime() - t0;
		ClientLightBudget.recordPoll(this.butter$pollNanos, done, deferred);
	}

	@Inject(method = "pollLightUpdates", at = @At("RETURN"), require = 0)
	private void butter$timeVanillaPoll(CallbackInfo ci) {
		if (this.butter$pollNanos < 0L) {
			this.butter$pollNanos = System.nanoTime() + this.butter$pollNanos;
			ClientLightBudget.recordPoll(this.butter$pollNanos, 0, false);
		}
	}

	@WrapOperation(method = "update", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/lighting/LevelLightEngine;runLightUpdates()I"))
	private int butter$timeRun(LevelLightEngine engine, Operation<Integer> original) {
		long t0 = System.nanoTime();
		int result = original.call(engine);
		ClientLightBudget.recordRun(Math.max(0L, this.butter$pollNanos), System.nanoTime() - t0);
		return result;
	}
}
