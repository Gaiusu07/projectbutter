package com.butter.mixin.server.sleep;

import com.butter.opt.server.SleepyBlockEntity;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Any item put into or taken out of a container block entity wakes it, even without {@code setChanged()}. */
@Mixin(BaseContainerBlockEntity.class)
public class ContainerWakeMixin {
	@Inject(method = "setItem", at = @At("RETURN"))
	private void butter$wakeOnSet(int slot, net.minecraft.world.item.ItemStack stack, CallbackInfo ci) {
		((SleepyBlockEntity) (Object) this).butter$wake();
	}

	@Inject(method = {"removeItem", "removeItemNoUpdate"}, at = @At("RETURN"))
	private void butter$wakeOnRemove(CallbackInfoReturnable<net.minecraft.world.item.ItemStack> cir) {
		((SleepyBlockEntity) (Object) this).butter$wake();
	}
}
