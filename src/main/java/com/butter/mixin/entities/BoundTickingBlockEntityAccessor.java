package com.butter.mixin.entities;

import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The block entity behind a chunk's ticker. */
@Mixin(targets = "net.minecraft.world.level.chunk.LevelChunk$BoundTickingBlockEntity")
public interface BoundTickingBlockEntityAccessor {
	@Accessor("blockEntity")
	BlockEntity butter$getBlockEntity();
}
