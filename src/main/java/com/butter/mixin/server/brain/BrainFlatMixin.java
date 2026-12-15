package com.butter.mixin.server.brain;

import com.butter.opt.server.BrainTweaks;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.schedule.Activity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.Map;
import java.util.Set;

/**
 * The brain's behavior table as flat arrays, in the table's own order ({@link BrainTweaks}).
 * One group per (priority, activity) entry, in the order vanilla's nested loops visit them.
 */
@Mixin(Brain.class)
public abstract class BrainFlatMixin<E extends LivingEntity> {
	@Shadow
	@Final
	private Map<Integer, Map<Activity, Set<BehaviorControl<? super E>>>> availableBehaviorsByPriority;

	@Shadow
	@Final
	private Set<Activity> activeActivities;

	@Unique
	private Activity[] butter$groupActivity;

	@Unique
	private BehaviorControl<? super E>[][] butter$groupBehaviors;

	@Unique
	private ArrayList<BehaviorControl<? super E>> butter$running;

	@Unique
	private boolean butter$tickingRunning;

	@Inject(method = {"addActivity", "removeAllBehaviors"}, at = @At("RETURN"))
	private void butter$tableChanged(CallbackInfo ci) {
		this.butter$groupActivity = null;
		this.butter$groupBehaviors = null;
	}

	@SuppressWarnings("unchecked")
	@Unique
	private void butter$ensureGroups() {
		if (this.butter$groupActivity != null) {
			return;
		}
		ArrayList<Activity> activities = new ArrayList<>();
		ArrayList<BehaviorControl<? super E>[]> groups = new ArrayList<>();
		for (Map<Activity, Set<BehaviorControl<? super E>>> byActivity : this.availableBehaviorsByPriority.values()) {
			for (Map.Entry<Activity, Set<BehaviorControl<? super E>>> entry : byActivity.entrySet()) {
				activities.add(entry.getKey());
				groups.add(entry.getValue().toArray(new BehaviorControl[0]));
			}
		}
		this.butter$groupBehaviors = groups.toArray(new BehaviorControl[0][]);
		this.butter$groupActivity = activities.toArray(new Activity[0]);
	}

	@Inject(method = "startEachNonRunningBehavior", at = @At("HEAD"), cancellable = true)
	private void butter$startEach(ServerLevel level, E entity, CallbackInfo ci) {
		if (!BrainTweaks.isEnabled()) {
			return;
		}
		butter$ensureGroups();
		BrainTweaks.brainTick();
		long time = level.getGameTime();
		Activity[] activities = this.butter$groupActivity;
		BehaviorControl<? super E>[][] groups = this.butter$groupBehaviors;
		for (int g = 0; g < activities.length; g++) {
			if (this.activeActivities.contains(activities[g])) {
				for (BehaviorControl<? super E> behavior : groups[g]) {
					if (behavior.getStatus() == Behavior.Status.STOPPED) {
						behavior.tryStart(level, entity, time);
					}
				}
			}
		}
		ci.cancel();
	}

	@Inject(method = "tickEachRunningBehavior", at = @At("HEAD"), cancellable = true)
	private void butter$tickRunning(ServerLevel level, E entity, CallbackInfo ci) {
		if (!BrainTweaks.isEnabled()) {
			return;
		}
		butter$ensureGroups();
		long time = level.getGameTime();
		boolean owned = !this.butter$tickingRunning;
		ArrayList<BehaviorControl<? super E>> running;
		if (owned) {
			if (this.butter$running == null) {
				this.butter$running = new ArrayList<>();
			}
			running = this.butter$running;
			this.butter$tickingRunning = true;
		} else {
			running = new ArrayList<>();
		}
		try {
			// Vanilla first collects every running behavior of every activity (getRunningBehaviors), then ticks them.
			for (BehaviorControl<? super E>[] group : this.butter$groupBehaviors) {
				for (BehaviorControl<? super E> behavior : group) {
					if (behavior.getStatus() == Behavior.Status.RUNNING) {
						running.add(behavior);
					}
				}
			}
			for (int i = 0; i < running.size(); i++) {
				running.get(i).tickOrStop(level, entity, time);
			}
		} finally {
			running.clear();
			if (owned) {
				this.butter$tickingRunning = false;
			}
		}
		ci.cancel();
	}
}
