package com.butter.mixin.server.hopper;

import com.butter.opt.server.SleepingHopperLevel;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Each server level keeps its sleeping hoppers by block position. */
@Mixin(ServerLevel.class)
public abstract class ServerLevelSleepingHoppersMixin implements SleepingHopperLevel {
	@Unique
	private final Long2ObjectOpenHashMap<HopperBlockEntity> butter$sleepingHoppers = new Long2ObjectOpenHashMap<>();

	@Override
	public Long2ObjectOpenHashMap<HopperBlockEntity> butter$sleepingHoppers() {
		return this.butter$sleepingHoppers;
	}
}
