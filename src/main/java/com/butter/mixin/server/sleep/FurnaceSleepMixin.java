package com.butter.mixin.server.sleep;

import com.butter.opt.server.BlockEntitySleep;
import com.butter.opt.server.SleepyBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlastFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraft.world.level.block.entity.SmokerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * An unlit furnace with no cooking progress does nothing on its tick until its items change (no
 * fuel, nothing to smelt, or the output is full). It sleeps then; putting in or taking out an item
 * wakes it. Furnace, blast furnace and smoker only.
 */
@Mixin(AbstractFurnaceBlockEntity.class)
public class FurnaceSleepMixin {
	@Shadow
	private int litTimeRemaining;

	@Shadow
	private int cookingTimer;

	@Inject(method = "serverTick", at = @At("RETURN"))
	private static void butter$sleepWhenIdle(ServerLevel level, BlockPos pos, BlockState state, AbstractFurnaceBlockEntity furnace, CallbackInfo ci) {
		Class<?> type = furnace.getClass();
		if (type != FurnaceBlockEntity.class && type != BlastFurnaceBlockEntity.class && type != SmokerBlockEntity.class) {
			return;
		}
		FurnaceSleepMixin self = (FurnaceSleepMixin) (Object) furnace;
		if (self.litTimeRemaining <= 0 && self.cookingTimer == 0 && BlockEntitySleep.canSleepProcessing()) {
			((SleepyBlockEntity) furnace).butter$sleep();
		}
	}

	@Inject(method = "setItem", at = @At("RETURN"))
	private void butter$wakeOnItem(int slot, ItemStack stack, CallbackInfo ci) {
		((SleepyBlockEntity) (Object) this).butter$wake();
	}

	@Inject(method = "loadAdditional", at = @At("RETURN"))
	private void butter$wakeOnLoad(ValueInput input, CallbackInfo ci) {
		((SleepyBlockEntity) (Object) this).butter$wake();
	}
}
