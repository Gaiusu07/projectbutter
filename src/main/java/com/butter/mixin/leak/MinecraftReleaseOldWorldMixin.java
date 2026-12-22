package com.butter.mixin.leak;

import com.butter.config.ButterConfigManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * After leaving a world, vanilla still points at it from the crosshair target ({@code crosshairPickEntity},
 * {@code hitResult}, the entity render dispatcher's copy) and from the main camera (its level and entity).
 * Those keep the whole old {@code ClientLevel} (chunks, entities) in memory until the next world is
 * joined. Butter clears them once the world is gone, as ModernFix does; they are set again on the next frame
 * in a world.
 */
@Mixin(Minecraft.class)
public class MinecraftReleaseOldWorldMixin {
	@Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;ZZ)V", at = @At("TAIL"), require = 0)
	private void butter$releaseAfterDisconnect(Screen screen, boolean keepResourcePacks, boolean stopSound, CallbackInfo ci) {
		butter$release();
	}

	@Inject(method = "clearClientLevel", at = @At("TAIL"), require = 0)
	private void butter$releaseAfterClear(Screen screen, CallbackInfo ci) {
		butter$release();
	}

	@org.spongepowered.asm.mixin.Unique
	private void butter$release() {
		Minecraft mc = (Minecraft) (Object) this;
		com.butter.opt.chunk.SectionCopyPool.clear();
		var general = ButterConfigManager.get().general;
		if (!general.modEnabled || !general.releaseOldWorld || mc.level != null) {
			return;
		}
		mc.crosshairPickEntity = null;
		mc.hitResult = null;
		mc.getEntityRenderDispatcher().crosshairPickEntity = null;
		CameraLeakAccessor camera = (CameraLeakAccessor) mc.gameRenderer.mainCamera();
		camera.butter$setEntity(null);
		camera.butter$setLevel(null);
	}
}
