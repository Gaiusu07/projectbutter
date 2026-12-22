package com.butter.mixin.entities;

import com.butter.opt.entities.WallCullState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Room for {@link com.butter.opt.entities.WallCuller}'s last answer; empty on the server's copies. */
@Mixin({Entity.class, BlockEntity.class})
public class WallCullStateMixin implements WallCullState.Holder {
	@Unique
	private WallCullState butter$wallCull;

	@Override
	public WallCullState butter$wallCullState() {
		return butter$wallCull;
	}

	@Override
	public void butter$setWallCullState(WallCullState state) {
		butter$wallCull = state;
	}
}
