package com.butter.mixin.render;

import com.butter.opt.render.pipeline.PipelineWarmup;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/** Times first-use pipeline compiles and joins a running warmup compile ({@link PipelineWarmup}). */
@Mixin(PipelineCache.class)
public class PipelineCacheWarmupMixin {
	@WrapOperation(method = "get", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/device/GpuDevice;compilePipeline(Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;Lcom/mojang/renderpearl/api/pipeline/ShaderSource;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"))
	private CompletableFuture<?> butter$warmCompile(GpuDevice device, RenderPipeline pipeline, ShaderSource source, Executor executor, Operation<CompletableFuture<?>> original) {
		@SuppressWarnings("unchecked")
		CompletableFuture<?> future = PipelineWarmup.onMiss((PipelineCache) (Object) this, pipeline,
			() -> (CompletableFuture) original.call(device, pipeline, source, executor));
		return future;
	}

	@WrapOperation(method = "get", at = @At(value = "INVOKE", target = "Ljava/util/concurrent/CompletableFuture;join()Ljava/lang/Object;"))
	private Object butter$timeStall(CompletableFuture<?> future, Operation<Object> original, @Local(argsOnly = true) RenderPipeline pipeline) {
		long start = System.nanoTime();
		try {
			return original.call(future);
		} finally {
			PipelineWarmup.onStall(pipeline, System.nanoTime() - start);
		}
	}
}
