package com.butter.mixin;

import com.butter.metrics.ServerLightStats;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Times the server light thread's batches and counts chunks lit ({@link ServerLightStats}). */
@Mixin(ThreadedLevelLightEngine.class)
public class ServerLightStatsMixin {
	@WrapMethod(method = "runUpdate", require = 0)
	private void butter$timeBatch(Operation<Void> original) {
		if (!com.butter.config.ButterConfigManager.get().general.diagnostics) {
			original.call();
			return;
		}
		long t0 = System.nanoTime();
		try {
			original.call();
		} finally {
			ServerLightStats.batch(t0, System.nanoTime() - t0);
		}
	}

	@Inject(method = "lightChunk", at = @At("HEAD"), require = 0)
	private void butter$countChunk(ChunkAccess chunk, boolean lighted, CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
		ServerLightStats.chunkLit();
	}
}
