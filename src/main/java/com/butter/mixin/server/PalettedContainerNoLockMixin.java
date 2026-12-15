package com.butter.mixin.server;

import com.butter.opt.server.ServerTweaks;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Every block read or write in a chunk section takes and drops a debug lock (a {@code Semaphore}
 * plus a {@code ReentrantLock} in {@code ThreadingDetector}) that only exists to crash loudly if two
 * threads touch the same section at once. World generation and block updates pay it millions of
 * times. As Lithium's {@code chunk.no_locking}, Butter skips it; the choice is made once per session
 * ({@link ServerTweaks#skipChunkLocks()}) so a skipped lock is never released.
 */
@Mixin(PalettedContainer.class)
public class PalettedContainerNoLockMixin {
	@Inject(method = "acquire", at = @At("HEAD"), cancellable = true)
	private void butter$skipAcquire(CallbackInfo ci) {
		if (ServerTweaks.skipChunkLocks()) {
			ci.cancel();
		}
	}

	@Inject(method = "release", at = @At("HEAD"), cancellable = true)
	private void butter$skipRelease(CallbackInfo ci) {
		if (ServerTweaks.skipChunkLocks()) {
			ci.cancel();
		}
	}
}
