package com.butter.mixin.entities;

import com.butter.opt.entities.ClientBlockEntityTickSkip;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Client level only: distant block entities outside the view skip most client ticks (see {@link ClientBlockEntityTickSkip}). */
@Mixin(Level.class)
public class ClientBlockEntityTickSkipMixin {
	@WrapOperation(
		method = "tickBlockEntities",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/entity/TickingBlockEntity;tick()V"),
		require = 0
	)
	private void butter$skipOffscreenClientTick(TickingBlockEntity ticker, Operation<Void> original) {
		Level self = (Level) (Object) this;
		if (self instanceof ClientLevel && ClientBlockEntityTickSkip.shouldSkip(ticker, self)) {
			return;
		}
		original.call(ticker);
	}
}
