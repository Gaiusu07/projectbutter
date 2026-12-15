package com.butter.mixin.render;

import com.butter.opt.render.direct.CubeFastPath;
import com.butter.opt.render.direct.DirectVertexWriter;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Entity model cubes through {@link CubeFastPath} (8 shared corners, one write per cube). */
@Mixin(ModelPart.Cube.class)
public class ModelPartCubeDirectMixin {
	@Shadow
	@Final
	public ModelPart.Polygon[] polygons;

	@Unique
	private Object butter$geometry;

	@Inject(method = "compile", at = @At("HEAD"), cancellable = true)
	private void butter$compileDirect(PoseStack.Pose pose, VertexConsumer consumer, int light, int overlay, int color, CallbackInfo ci) {
		if (!DirectVertexWriter.isEnabled()) {
			return;
		}
		Object result = CubeFastPath.render(butter$geometry, polygons, pose, consumer, light, overlay, color);
		butter$geometry = result;
		if (!(result instanceof CubeFastPath.Unsupported)) {
			ci.cancel();
		}
	}
}
