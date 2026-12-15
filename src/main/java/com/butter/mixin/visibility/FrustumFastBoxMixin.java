package com.butter.mixin.visibility;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.AABB;
import org.joml.FrustumIntersection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * {@code Frustum.isVisible(AABB)} (entities, block entities, particles from many mods) asks JOML's
 * {@code intersectAab}, which also works out whether the box is fully inside, and only needs to know it is not
 * outside. {@code testAab} answers just that with the very same plane tests, so the answer is identical. Left to
 * Polydium when it is installed (it replaces this test itself).
 */
@Mixin(Frustum.class)
public class FrustumFastBoxMixin {
	@Unique
	private static final boolean BUTTER$POLYDIUM = FabricLoader.getInstance().isModLoaded("polydium");

	@Shadow
	@Final
	private FrustumIntersection intersection;
	@Shadow
	private double camX;
	@Shadow
	private double camY;
	@Shadow
	private double camZ;

	@Inject(method = "isVisible(Lnet/minecraft/world/phys/AABB;)Z", at = @At("HEAD"), cancellable = true, require = 0)
	private void butter$testBoxOnly(AABB bb, CallbackInfoReturnable<Boolean> cir) {
		if (BUTTER$POLYDIUM) {
			return;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled || !config.visibility.fastFrustumBoxTest) {
			return;
		}
		cir.setReturnValue(this.intersection.testAab(
			(float) (bb.minX - this.camX), (float) (bb.minY - this.camY), (float) (bb.minZ - this.camZ),
			(float) (bb.maxX - this.camX), (float) (bb.maxY - this.camY), (float) (bb.maxZ - this.camZ)));
	}
}
