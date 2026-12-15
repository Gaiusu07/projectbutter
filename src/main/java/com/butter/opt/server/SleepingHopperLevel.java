package com.butter.opt.server;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.world.level.block.entity.HopperBlockEntity;

/** Added to {@code ServerLevel}: its sleeping hoppers by block position. */
public interface SleepingHopperLevel {
	Long2ObjectOpenHashMap<HopperBlockEntity> butter$sleepingHoppers();
}
