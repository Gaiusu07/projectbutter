package com.butter.mixin.server.hopper;

import com.butter.opt.server.HopperSleep;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** An item or container entity whose box changes wakes the sleeping hoppers it may reach ({@link HopperSleep}). */
@Mixin(Entity.class)
public abstract class EntityHopperWakeMixin {
	@Inject(method = "setBoundingBox", at = @At("RETURN"))
	private void butter$wakeHoppers(CallbackInfo ci) {
		if (HopperSleep.sleepers != 0) {
			HopperSleep.onEntityBox((Entity) (Object) this);
		}
	}
}
