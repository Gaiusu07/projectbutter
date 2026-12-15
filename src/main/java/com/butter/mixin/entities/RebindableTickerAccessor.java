package com.butter.mixin.entities;

import net.minecraft.world.level.block.entity.TickingBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The ticker a chunk's rebindable wrapper currently delegates to. */
@Mixin(targets = "net.minecraft.world.level.chunk.LevelChunk$RebindableTickingBlockEntityWrapper")
public interface RebindableTickerAccessor {
	@Accessor("ticker")
	TickingBlockEntity butter$getTicker();
}
