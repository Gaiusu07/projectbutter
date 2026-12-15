package com.butter.mixin.visibility;

import net.minecraft.client.renderer.culling.Frustum;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Zero-allocation primitive AABB frustum check invoker for empty-air section bridging.
 */
@Mixin(Frustum.class)
public interface FrustumAccessor {
	@Invoker("cubeInFrustum")
	int butter$cubeInFrustum(double minX, double minY, double minZ, double maxX, double maxY, double maxZ);
}
