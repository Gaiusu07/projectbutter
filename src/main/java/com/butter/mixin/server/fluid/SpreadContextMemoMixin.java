package com.butter.mixin.server.fluid;

import com.butter.opt.server.FluidTweaks;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/** Gives each spread's context a memory of slope-search answers ({@link FluidTweaks}). */
@Mixin(targets = "net.minecraft.world.level.material.FlowingFluid$SpreadContext")
public abstract class SpreadContextMemoMixin implements FluidTweaks.SlopeMemo {
	@Shadow
	@Final
	private BlockPos origin;

	@Unique
	private Long2IntOpenHashMap butter$memo;

	@Unique
	private long butter$key(BlockPos pos, int depth, Direction from) {
		long dx = (pos.getX() - this.origin.getX()) & 0xFFFFL;
		long dy = (pos.getY() - this.origin.getY()) & 0xFFL;
		long dz = (pos.getZ() - this.origin.getZ()) & 0xFFFFL;
		long dir = from == null ? 7L : from.ordinal();
		return dx << 48 | dy << 40 | dz << 24 | ((long) depth & 0x1FFFFFL) << 3 | dir;
	}

	@Override
	public int butter$recall(BlockPos pos, int depth, Direction from) {
		if (this.butter$memo == null) {
			return Integer.MIN_VALUE;
		}
		return this.butter$memo.get(this.butter$key(pos, depth, from));
	}

	@Override
	public void butter$remember(BlockPos pos, int depth, Direction from, int distance) {
		if (this.butter$memo == null) {
			this.butter$memo = new Long2IntOpenHashMap(64);
			this.butter$memo.defaultReturnValue(Integer.MIN_VALUE);
		}
		this.butter$memo.put(this.butter$key(pos, depth, from), distance);
	}
}
