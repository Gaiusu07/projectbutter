package com.butter.mixin.chunk;

import com.butter.core.ButterClientMod;
import com.butter.opt.chunk.ChunkMeshBufferPool;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.SectionBufferBuilderPool;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Intercepts {@link SectionBufferBuilderPool} acquire/release/close to reuse thread-local
 * builder packs and scratch buffers with safe fallback to the vanilla queue.
 */
@Mixin(value = SectionBufferBuilderPool.class, priority = 1100)
public class SectionBufferBuilderPoolMixin {
	@Inject(method = "acquire", at = @At("HEAD"), cancellable = true)
	private void butter$acquireThreadLocalPack(CallbackInfoReturnable<SectionBufferBuilderPack> cir) {
		ChunkMeshBufferPool pool = ChunkMeshBufferPool.getInstance();
		if (!pool.isEnabled()) {
			return;
		}
		try {
			SectionBufferBuilderPack threadPack = pool.acquireThreadLocal();
			if (threadPack != null) {
				cir.setReturnValue(threadPack);
			}
		} catch (Throwable t) {
			pool.tripFallback("SectionBufferBuilderPoolMixin.acquire", t);
		}
	}

	@Inject(method = "release", at = @At("HEAD"), cancellable = true)
	private void butter$releaseThreadLocalPack(SectionBufferBuilderPack pack, CallbackInfo ci) {
		ChunkMeshBufferPool pool = ChunkMeshBufferPool.getInstance();
		try {
			if (pool.releaseThreadLocal(pack)) {
				ci.cancel();
			}
		} catch (Throwable t) {
			pool.tripFallback("SectionBufferBuilderPoolMixin.release", t);
		}
	}

	@Inject(method = "close", at = @At("TAIL"))
	private void butter$closeThreadLocalPacks(CallbackInfo ci) {
		try {
			ChunkMeshBufferPool.getInstance().closeAll();
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] SectionBufferBuilderPool close cleanup error.", t);
		}
	}
}
