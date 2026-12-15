package com.butter.mixin.entities;

import com.butter.opt.entities.EntityModelPrewarmer;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public class MinecraftEntityPrewarmMixin {
	@Inject(method = "runTick", at = @At("HEAD"), require = 0)
	private void butter$prewarmEntities(boolean advanceGameTime, CallbackInfo ci) {
		try {
			EntityModelPrewarmer.getInstance().onFrame((Minecraft) (Object) this);
		} catch (Throwable ignored) {
		}
	}
}
