package com.butter.opt.server;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/** Added to {@code HopperBlockEntity}: the idle-hopper sleep of {@link HopperSleep}. */
public interface SleepingHopper {
	/** True when this tick's item move can be skipped; wakes the hopper when something it checks changed. */
	boolean butter$staysAsleep(Level level, BlockPos pos, BlockState state);

	/** Called after a move that changed nothing: falls asleep when nothing can come in. */
	void butter$trySleep(Level level, BlockPos pos, BlockState state);

	void butter$wake();
}
