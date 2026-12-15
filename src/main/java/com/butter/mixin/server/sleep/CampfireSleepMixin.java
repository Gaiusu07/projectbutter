package com.butter.mixin.server.sleep;

import com.butter.opt.server.BlockEntitySleep;
import com.butter.opt.server.SleepyBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * On the server a lit campfire's tick only cooks the food on it, and an unlit one's only cools that
 * food's progress down. With no food (lit) or no progress left (unlit) the tick does nothing, so the
 * campfire sleeps until food is placed, its data is loaded or its block changes (lit/unlit).
 */
@Mixin(CampfireBlockEntity.class)
public class CampfireSleepMixin {
	@Shadow
	@Final
	private NonNullList<ItemStack> items;

	@Shadow
	@Final
	private int[] cookingProgress;

	@Inject(method = "cookTick", at = @At("RETURN"))
	private static void butter$sleepWhenEmpty(ServerLevel level, BlockPos pos, BlockState state, CampfireBlockEntity campfire,
		net.minecraft.world.item.crafting.RecipeManager.CachedCheck<?, ?> check, CallbackInfo ci) {
		if (campfire.getClass() != CampfireBlockEntity.class || !BlockEntitySleep.isEnabled()) {
			return;
		}
		for (ItemStack stack : ((CampfireSleepMixin) (Object) campfire).items) {
			if (!stack.isEmpty()) {
				return;
			}
		}
		((SleepyBlockEntity) campfire).butter$sleep();
	}

	@Inject(method = "cooldownTick", at = @At("RETURN"))
	private static void butter$sleepWhenCold(Level level, BlockPos pos, BlockState state, CampfireBlockEntity campfire, CallbackInfo ci) {
		if (campfire.getClass() != CampfireBlockEntity.class || level.isClientSide() || !BlockEntitySleep.isEnabled()) {
			return;
		}
		for (int progress : ((CampfireSleepMixin) (Object) campfire).cookingProgress) {
			if (progress > 0) {
				return;
			}
		}
		((SleepyBlockEntity) campfire).butter$sleep();
	}

	@Inject(method = "placeFood", at = @At("RETURN"))
	private void butter$wakeOnFood(ServerLevel level, LivingEntity entity, ItemStack stack, CallbackInfoReturnable<Boolean> cir) {
		((SleepyBlockEntity) (Object) this).butter$wake();
	}

	@Inject(method = "loadAdditional", at = @At("RETURN"))
	private void butter$wakeOnLoad(ValueInput input, CallbackInfo ci) {
		((SleepyBlockEntity) (Object) this).butter$wake();
	}
}
