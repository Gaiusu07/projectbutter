package com.butter.mixin.server.hopper;

import com.butter.opt.server.ContainerEntityIndex;
import com.butter.opt.server.HopperSleep;
import com.butter.opt.server.SleepingHopper;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.WorldlyContainerHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * The sleep of idle hoppers ({@link HopperSleep}). {@code pushItemsTick} still counts the cooldown and
 * stamps the tick time; only the call that searches and moves items is skipped while asleep.
 */
@Mixin(HopperBlockEntity.class)
public abstract class HopperSleepMixin implements SleepingHopper {
	@Unique
	private static final int RETRY_TICKS = 20;

	@Unique
	private boolean butter$asleep;

	@Unique
	private BlockState butter$ownState;

	@Unique
	private BlockState butter$aboveState;

	@Unique
	private ServerLevel butter$sleepLevel;

	@Unique
	private long butter$sleepKey;

	@Unique
	private long butter$retryAt;

	@WrapOperation(method = "pushItemsTick",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/entity/HopperBlockEntity;tryMoveItems(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/entity/HopperBlockEntity;Ljava/util/function/BooleanSupplier;)Z"))
	private static boolean butter$sleepOrMove(Level level, BlockPos pos, BlockState state, HopperBlockEntity hopper, BooleanSupplier suck,
		Operation<Boolean> original) {
		SleepingHopper sleeper = (SleepingHopper) hopper;
		if (sleeper.butter$staysAsleep(level, pos, state)) {
			return false;
		}
		boolean moved = original.call(level, pos, state, hopper, suck);
		if (!moved) {
			sleeper.butter$trySleep(level, pos, state);
		}
		return moved;
	}

	@Override
	public boolean butter$staysAsleep(Level level, BlockPos pos, BlockState state) {
		if (!this.butter$asleep) {
			return false;
		}
		HopperBlockEntity self = (HopperBlockEntity) (Object) this;
		if (!HopperSleep.isEnabled() || state != this.butter$ownState || !self.isEmpty()
			|| level.getBlockState(pos.above()) != this.butter$aboveState) {
			butter$wake();
			return false;
		}
		HopperSleep.skipped();
		return true;
	}

	@Override
	public void butter$trySleep(Level level, BlockPos pos, BlockState state) {
		if (this.butter$asleep || !(level instanceof ServerLevel server) || !HopperSleep.isEnabled()) {
			return;
		}
		long now = level.getGameTime();
		HopperBlockEntity self = (HopperBlockEntity) (Object) this;
		if (now < this.butter$retryAt || !state.getValue(HopperBlock.ENABLED) || !self.isEmpty()) {
			return;
		}
		BlockState above = level.getBlockState(pos.above());
		if (above.hasBlockEntity() || above.getBlock() instanceof WorldlyContainerHolder) {
			this.butter$retryAt = now + RETRY_TICKS;
			return;
		}
		// The same space vanilla searches for a container entity above (getEntityContainer) and for items.
		double x = self.getLevelX();
		double y = self.getLevelY() + 1.0;
		double z = self.getLevelZ();
		AABB containerBox = new AABB(x - 0.5, y - 0.5, z - 0.5, x + 0.5, y + 0.5, z + 0.5);
		List<Entity> containers = ContainerEntityIndex.find(level, null, containerBox, EntitySelector.CONTAINER_ENTITY_SELECTOR);
		if (containers == null) {
			containers = level.getEntities((Entity) null, containerBox, EntitySelector.CONTAINER_ENTITY_SELECTOR);
		}
		if (!containers.isEmpty() || !HopperBlockEntity.getItemsAtAndAbove(level, self).isEmpty()) {
			this.butter$retryAt = now + RETRY_TICKS;
			HopperSleep.failedTry();
			return;
		}
		this.butter$asleep = true;
		this.butter$ownState = state;
		this.butter$aboveState = above;
		this.butter$sleepLevel = server;
		this.butter$sleepKey = pos.asLong();
		HopperSleep.sleepingIn(server).put(this.butter$sleepKey, self);
		HopperSleep.sleepers++;
		HopperSleep.slept();
	}

	@Override
	public void butter$wake() {
		if (!this.butter$asleep) {
			return;
		}
		this.butter$asleep = false;
		this.butter$ownState = null;
		this.butter$aboveState = null;
		if (this.butter$sleepLevel != null) {
			var map = HopperSleep.sleepingIn(this.butter$sleepLevel);
			if (map.get(this.butter$sleepKey) == (Object) this) {
				map.remove(this.butter$sleepKey);
			}
			this.butter$sleepLevel = null;
		}
		HopperSleep.sleepers--;
	}
}
