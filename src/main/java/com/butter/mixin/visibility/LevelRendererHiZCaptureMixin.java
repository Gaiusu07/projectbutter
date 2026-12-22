package com.butter.mixin.visibility;

import com.butter.opt.visibility.gpu.GpuOcclusionCuller;
import com.butter.opt.visibility.occlusion.HiZOcclusion;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.commands.RenderPass;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Between opaque terrain and solid features (entities), runs the second terrain pass of the GPU occlusion
 * culling, or captures the terrain-only depth for the CPU one, as Polydium does. Either has to end the main pass to sample its depth, so the
 * resumed pass replaces the main pass's local for everything drawn after (translucents included)
 * and is the one vanilla closes at the end.
 */
@Mixin(LevelRenderer.class)
public class LevelRendererHiZCaptureMixin {
	@WrapOperation(
		method = "lambda$addMainPass$0",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;executeSolid(Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;Lcom/mojang/renderpearl/api/commands/RenderPass;)V")
	)
	private void butter$aroundSolid(
		LevelRenderer self,
		ChunkSectionsToRender sections,
		FeatureRenderDispatcher.PreparedFrame frame,
		RenderPass pass,
		Operation<Void> original,
		@Local RenderTarget mainTarget,
		@Local LocalRef<RenderPass> mainPass
	) {
		HiZOcclusion occlusion = HiZOcclusion.getInstance();
		GpuOcclusionCuller culler = GpuOcclusionCuller.getInstance();
		occlusion.beginMainPass(mainTarget);
		culler.beginMainPass(mainTarget, pass);
		try {
			original.call(self, sections, frame, pass);
		} finally {
			RenderPass culled = culler.endMainPass();
			RenderPass captured = occlusion.endMainPass();
			RenderPass resumed = captured != null ? captured : culled;
			// Only when no other mod already swapped the main pass after ours (its pass is the live one then).
			if (resumed != null && (mainPass.get() == pass || mainPass.get() == null)) {
				mainPass.set(resumed);
			}
		}
	}

	@WrapOperation(
		method = "executeSolid",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;executeSolid(Lcom/mojang/renderpearl/api/commands/RenderPass;)V")
	)
	private void butter$captureBeforeSolidFeatures(FeatureRenderDispatcher.PreparedFrame frame, RenderPass pass, Operation<Void> original) {
		RenderPass live = GpuOcclusionCuller.getInstance().runSecondPass(pass);
		original.call(frame, HiZOcclusion.getInstance().captureIfDue(live));
	}
}
