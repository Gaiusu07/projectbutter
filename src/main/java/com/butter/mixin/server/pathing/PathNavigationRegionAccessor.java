package com.butter.mixin.server.pathing;

import net.minecraft.world.level.Level;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(PathNavigationRegion.class)
public interface PathNavigationRegionAccessor {
	@Accessor("chunks")
	ChunkAccess[][] butter$chunks();

	@Accessor("centerX")
	int butter$centerX();

	@Accessor("centerZ")
	int butter$centerZ();

	@Accessor("level")
	Level butter$level();
}
