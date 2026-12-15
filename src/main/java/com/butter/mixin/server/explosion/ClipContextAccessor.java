package com.butter.mixin.server.explosion;

import net.minecraft.world.level.ClipContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ClipContext.class)
public interface ClipContextAccessor {
	@Accessor("block")
	ClipContext.Block butter$block();

	@Accessor("fluid")
	ClipContext.Fluid butter$fluid();
}
