package com.butter.mixin.server.pathing;

import com.butter.opt.server.PathStateCache;
import com.butter.opt.server.PathTweaks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(BlockBehaviour.BlockStateBase.class)
public abstract class BlockStatePathCacheMixin implements PathStateCache {
	@Unique
	private PathTweaks.Info butter$pathInfo;

	@Override
	public PathTweaks.Info butter$pathInfo() {
		return this.butter$pathInfo;
	}

	@Override
	public void butter$setPathInfo(PathTweaks.Info info) {
		this.butter$pathInfo = info;
	}
}
