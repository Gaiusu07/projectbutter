package com.butter.mixin.particles;

import com.butter.opt.particles.ParticleBatches;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.QuadParticleFeatureRenderer;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Hands layers to {@link ParticleBatches} and draws what it took on. */
@Mixin(QuadParticleFeatureRenderer.class)
public class QuadParticleFeatureRendererMixin {
	@Unique
	private StagedVertexBuffer.Draw butter$writing;

	@WrapOperation(method = "prepareGroup", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/StagedVertexBuffer;getVertexBuilder(Lnet/minecraft/client/renderer/StagedVertexBuffer$Draw;)Lcom/mojang/blaze3d/vertex/VertexConsumer;"))
	private VertexConsumer butter$rememberDraw(StagedVertexBuffer buffer, StagedVertexBuffer.Draw draw, Operation<VertexConsumer> original) {
		this.butter$writing = draw;
		return original.call(buffer, draw);
	}

	@WrapWithCondition(method = "prepareGroup", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/state/level/QuadParticleRenderState;buildLayer(Lnet/minecraft/client/particle/SingleQuadParticle$Layer;Lcom/mojang/blaze3d/vertex/VertexConsumer;)V"))
	private boolean butter$writeRecords(QuadParticleRenderState state, SingleQuadParticle.Layer layer, VertexConsumer consumer) {
		return !ParticleBatches.write(state, layer, this.butter$writing, consumer);
	}

	@WrapOperation(method = "drawLayers", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/StagedVertexBuffer;getExecuteInfo(Lnet/minecraft/client/renderer/StagedVertexBuffer$Draw;)Lnet/minecraft/client/renderer/StagedVertexBuffer$ExecuteInfo;"))
	private static StagedVertexBuffer.ExecuteInfo butter$beginDraw(StagedVertexBuffer buffer, StagedVertexBuffer.Draw draw, Operation<StagedVertexBuffer.ExecuteInfo> original) {
		StagedVertexBuffer.ExecuteInfo info = original.call(buffer, draw);
		ParticleBatches.beginDraw(draw, info);
		return info;
	}

	@ModifyExpressionValue(method = "drawLayers", at = {
		@At(value = "INVOKE", target = "Lnet/minecraft/client/particle/SingleQuadParticle$Layer;pipeline()Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;"),
		@At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/QuadParticleFeatureRenderer;getOitPipeline(Lnet/minecraft/client/renderer/oit/OitStage;Lnet/minecraft/client/particle/SingleQuadParticle$Layer;)Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;")
	})
	private static RenderPipeline butter$batchPipeline(RenderPipeline source) {
		return ParticleBatches.pipelineFor(source);
	}

	@WrapOperation(method = "drawLayers", at = @At(value = "INVOKE",
		target = "Lcom/mojang/renderpearl/api/commands/RenderPass;setVertexBuffer(ILcom/mojang/renderpearl/api/buffers/GpuBufferSlice;)V"))
	private static void butter$bindRecords(RenderPass pass, int slot, GpuBufferSlice vertices, Operation<Void> original) {
		original.call(pass, slot, ParticleBatches.isDrawing()
			? vertices.slice(ParticleBatches.recordOffset(), (long) ParticleBatches.recordCount() * ParticleBatches.RECORD_BYTES)
			: vertices);
	}

	@WrapOperation(method = "drawLayers", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/commands/RenderPass;drawIndexed(IIIII)V"))
	private static void butter$drawRecords(RenderPass pass, int indices, int instances, int firstIndex, int baseVertex, int firstInstance, Operation<Void> original) {
		if (ParticleBatches.isDrawing()) {
			original.call(pass, 6, ParticleBatches.recordCount(), 0, 0, 0);
		} else {
			original.call(pass, indices, instances, firstIndex, baseVertex, firstInstance);
		}
	}

	@Inject(method = "finishExecute", at = @At("HEAD"))
	private void butter$endFrame(FeatureFrameContext context, CallbackInfo ci) {
		ParticleBatches.endFrame();
		this.butter$writing = null;
	}
}
