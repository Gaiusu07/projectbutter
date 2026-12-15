package com.butter.mixin;

import com.butter.metrics.ButterMetrics;
import com.butter.metrics.FramePhase;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;

/** Times the whole level render inside {@link FramePhase#RENDER} (hitch log detail). */
@Mixin(value = LevelRenderer.class, priority = 500)
public class LevelRendererRenderPhaseMixin {
	@WrapMethod(method = "render", require = 0)
	private void butter$timeRender(
		GraphicsResourceAllocator allocator,
		boolean a,
		CameraRenderState camera,
		GpuBufferSlice slice,
		Vector4f fog,
		boolean b,
		boolean c,
		Operation<Void> original
	) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(allocator, a, camera, slice, fog, b, c);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.RENDER_LEVEL, t);
		}
	}
}
