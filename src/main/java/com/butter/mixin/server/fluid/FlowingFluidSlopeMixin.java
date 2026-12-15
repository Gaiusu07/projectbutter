package com.butter.mixin.server.fluid;

import com.butter.opt.server.FluidTweaks;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import org.spongepowered.asm.mixin.Mixin;

/** Each branch of the slope search is searched once per spread ({@link FluidTweaks}). */
@Mixin(FlowingFluid.class)
// No "extends": a mixin may only extend its target's superclass, and extending FlowingFluid itself
// made Mixin reject the whole class at startup, so the memo never ran.
public abstract class FlowingFluidSlopeMixin {
	@WrapMethod(method = "getSlopeDistance")
	private int butter$rememberBranch(LevelReader level, BlockPos pos, int depth, Direction from, BlockState state,
		FlowingFluid.SpreadContext context, Operation<Integer> original) {
		if (context == null || !FluidTweaks.isEnabled() || !FluidTweaks.usesVanillaSearch(this)) {
			return original.call(level, pos, depth, from, state, context);
		}
		FluidTweaks.SlopeMemo memo = (FluidTweaks.SlopeMemo) context;
		int known = memo.butter$recall(pos, depth, from);
		if (known != Integer.MIN_VALUE) {
			FluidTweaks.remembered();
			return known;
		}
		int distance = original.call(level, pos, depth, from, state, context);
		memo.butter$remember(pos, depth, from, distance);
		FluidTweaks.searched();
		return distance;
	}
}
