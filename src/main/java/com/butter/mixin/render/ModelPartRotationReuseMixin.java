package com.butter.mixin.render;

import com.butter.opt.render.direct.DirectVertexWriter;
import com.butter.opt.render.direct.QuadFastPaths;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.model.geom.ModelPart;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * {@code translateAndRotate} builds a throwaway quaternion for every rotated part of every model
 * each frame; it is fully overwritten by {@code rotationZYX} and only read by
 * {@code PoseStack.rotate}, so one reused instance gives the same result.
 */
@Mixin(ModelPart.class)
public class ModelPartRotationReuseMixin {
	@WrapOperation(method = "translateAndRotate", at = @At(value = "NEW", target = "()Lorg/joml/Quaternionf;"))
	private Quaternionf butter$reuseRotation(Operation<Quaternionf> original) {
		return DirectVertexWriter.isEnabled() ? QuadFastPaths.partRotation() : original.call();
	}
}
