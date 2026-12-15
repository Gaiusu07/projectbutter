package com.butter.mixin.entities;

import com.butter.opt.entities.EntityOcclusionCuller;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips the client tick of distant entities hidden behind terrain, keeping only
 * {@code commonTick()} (old position, network interpolation, tick count) so the entity is
 * where it should be when it comes back into view. See {@link EntityOcclusionCuller}.
 */
@Mixin(ClientLevel.class)
public class ClientLevelTickCullingMixin {
	@Inject(method = "tickNonPassenger", at = @At("HEAD"), cancellable = true)
	private void butter$skipHiddenEntityTick(Entity entity, CallbackInfo ci) {
		if (EntityOcclusionCuller.getInstance().shouldSkipTick(entity)) {
			entity.commonTick();
			ci.cancel();
		}
	}
}
