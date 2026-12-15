package com.butter.mixin.server.goal;

import com.butter.opt.server.GoalTweaks;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.goal.MoveToBlockGoal;
import net.minecraft.world.entity.ai.goal.RemoveBlockGoal;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** {@code RemoveBlockGoal}'s search ends at once when no section in reach holds the block ({@link GoalTweaks}). */
@Mixin(MoveToBlockGoal.class)
public abstract class MoveToBlockGoalSearchMixin {
	@Shadow
	@Final
	protected PathfinderMob mob;

	@Shadow
	@Final
	private int searchRange;

	@Shadow
	@Final
	private int verticalSearchRange;

	@Shadow
	protected int verticalSearchStart;

	@Inject(method = "findNearestBlock", at = @At("HEAD"), cancellable = true)
	private void butter$noBlockInReach(CallbackInfoReturnable<Boolean> cir) {
		if (!((Object) this instanceof RemoveBlockGoal) || !GoalTweaks.isEnabled() || !GoalTweaks.usesVanillaCheck(this)) {
			return;
		}
		if (GoalTweaks.surelyAbsent(this.mob.level(), this.mob.blockPosition(), this.searchRange, this.verticalSearchRange,
			this.verticalSearchStart, ((RemoveBlockGoalAccessor) this).butter$blockToRemove())) {
			cir.setReturnValue(false);
		}
	}
}
