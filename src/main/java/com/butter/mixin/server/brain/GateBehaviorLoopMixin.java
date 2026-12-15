package com.butter.mixin.server.brain;

import com.butter.opt.server.BrainTweaks;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.behavior.GateBehavior;
import net.minecraft.world.entity.ai.behavior.ShufflingList;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.Set;

/**
 * {@code GateBehavior} with loops instead of streams ({@link BrainTweaks}). Each loop checks a
 * behavior's status when the stream would reach it, so behaviors started or stopped by earlier ones
 * are seen the same way, and "run one" stops at the first behavior that starts, like {@code findFirst}.
 */
@Mixin(GateBehavior.class)
public abstract class GateBehaviorLoopMixin<E extends LivingEntity> {
	@Shadow
	@Final
	private Set<MemoryModuleType<?>> exitErasedMemories;

	@Shadow
	@Final
	private GateBehavior.OrderPolicy orderPolicy;

	@Shadow
	@Final
	private GateBehavior.RunningPolicy runningPolicy;

	@Shadow
	@Final
	private ShufflingList<BehaviorControl<? super E>> behaviors;

	@Shadow
	private Behavior.Status status;

	@Shadow
	private boolean hasRequiredMemories(E entity) {
		throw new AssertionError();
	}

	@SuppressWarnings("unchecked")
	private List<ShufflingList.WeightedEntry<BehaviorControl<? super E>>> butter$entries() {
		return ((ShufflingListAccessor<BehaviorControl<? super E>>) (Object) this.behaviors).butter$entries();
	}

	@Inject(method = "tryStart", at = @At("HEAD"), cancellable = true)
	private void butter$tryStart(ServerLevel level, E entity, long time, CallbackInfoReturnable<Boolean> cir) {
		GateBehavior.RunningPolicy policy = this.runningPolicy;
		if (policy != GateBehavior.RunningPolicy.RUN_ONE && policy != GateBehavior.RunningPolicy.TRY_ALL || !BrainTweaks.isEnabled()) {
			return;
		}
		BrainTweaks.groupCall();
		if (!this.hasRequiredMemories(entity)) {
			cir.setReturnValue(false);
			return;
		}
		this.status = Behavior.Status.RUNNING;
		this.orderPolicy.apply(this.behaviors);
		List<ShufflingList.WeightedEntry<BehaviorControl<? super E>>> entries = butter$entries();
		if (policy == GateBehavior.RunningPolicy.RUN_ONE) {
			for (int i = 0; i < entries.size(); i++) {
				BehaviorControl<? super E> behavior = entries.get(i).getData();
				if (behavior.getStatus() == Behavior.Status.STOPPED && behavior.tryStart(level, entity, time)) {
					break;
				}
			}
		} else {
			for (int i = 0; i < entries.size(); i++) {
				BehaviorControl<? super E> behavior = entries.get(i).getData();
				if (behavior.getStatus() == Behavior.Status.STOPPED) {
					behavior.tryStart(level, entity, time);
				}
			}
		}
		cir.setReturnValue(true);
	}

	@Inject(method = "tickOrStop", at = @At("HEAD"), cancellable = true)
	private void butter$tickOrStop(ServerLevel level, E entity, long time, CallbackInfo ci) {
		if (!BrainTweaks.isEnabled()) {
			return;
		}
		BrainTweaks.groupCall();
		List<ShufflingList.WeightedEntry<BehaviorControl<? super E>>> entries = butter$entries();
		for (int i = 0; i < entries.size(); i++) {
			BehaviorControl<? super E> behavior = entries.get(i).getData();
			if (behavior.getStatus() == Behavior.Status.RUNNING) {
				behavior.tickOrStop(level, entity, time);
			}
		}
		boolean noneRunning = true;
		for (int i = 0; i < entries.size(); i++) {
			if (entries.get(i).getData().getStatus() == Behavior.Status.RUNNING) {
				noneRunning = false;
				break;
			}
		}
		if (noneRunning) {
			((GateBehavior<E>) (Object) this).doStop(level, entity, time);
		}
		ci.cancel();
	}

	@Inject(method = "doStop", at = @At("HEAD"), cancellable = true)
	private void butter$doStop(ServerLevel level, E entity, long time, CallbackInfo ci) {
		if (!BrainTweaks.isEnabled()) {
			return;
		}
		this.status = Behavior.Status.STOPPED;
		List<ShufflingList.WeightedEntry<BehaviorControl<? super E>>> entries = butter$entries();
		for (int i = 0; i < entries.size(); i++) {
			BehaviorControl<? super E> behavior = entries.get(i).getData();
			if (behavior.getStatus() == Behavior.Status.RUNNING) {
				behavior.doStop(level, entity, time);
			}
		}
		Brain<?> brain = entity.getBrain();
		this.exitErasedMemories.forEach(brain::eraseMemory);
		ci.cancel();
	}
}
