package com.butter.mixin.server;

import com.butter.opt.server.NavigatingLevel;
import com.butter.opt.server.ServerTweaks;
import com.butter.opt.server.TrackedNavigation;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import it.unimi.dsi.fastutil.objects.ReferenceArrayList;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.pathfinder.Path;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Iterator;
import java.util.Set;

/**
 * When a block's collision shape changes, vanilla walks every loaded mob and asks its navigation
 * whether the change crosses its path. A navigation without a path always answers no, and most mobs
 * are idle. As Lithium's {@code entity.inactive_navigations}, Butter walks only the mobs whose
 * navigation holds a path, plus the mobs riding them (a rider steers with its vehicle's navigation),
 * and lets vanilla ask them the same question. The mobs vanilla would act on are all in that list,
 * so the outcome is the same.
 */
@Mixin(ServerLevel.class)
public class ServerLevelNavigationMixin implements NavigatingLevel {
	@Shadow
	@Final
	private Set<Mob> navigatingMobs;

	@Unique
	private final Set<PathNavigation> butter$activeNavigations = new ReferenceOpenHashSet<>();

	@Override
	public Set<PathNavigation> butter$activeNavigations() {
		return this.butter$activeNavigations;
	}

	@WrapOperation(method = "sendBlockUpdated(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;I)V",
		at = @At(value = "INVOKE", target = "Ljava/util/Set;iterator()Ljava/util/Iterator;"))
	private Iterator<Mob> butter$activeMobs(Set<Mob> mobs, Operation<Iterator<Mob>> original) {
		if (mobs != this.navigatingMobs || !ServerTweaks.trackIdleNavigation()) {
			return original.call(mobs);
		}
		ReferenceOpenHashSet<Mob> seen = new ReferenceOpenHashSet<>();
		ReferenceArrayList<Mob> out = new ReferenceArrayList<>();
		Iterator<PathNavigation> it = this.butter$activeNavigations.iterator();
		while (it.hasNext()) {
			PathNavigation navigation = it.next();
			Path path = navigation.getPath();
			Mob owner = ((PathNavigationAccessor) navigation).butter$mob();
			if (path == null || owner == null || owner.isRemoved()) {
				it.remove();
				((TrackedNavigation) navigation).butter$untrack();
				continue;
			}
			butter$addWithRiders(owner, mobs, seen, out);
		}
		ServerTweaks.navigationUpdate(mobs.size(), out.size());
		return out.iterator();
	}

	@Unique
	private static void butter$addWithRiders(Mob mob, Set<Mob> mobs, Set<Mob> seen, ReferenceArrayList<Mob> out) {
		if (mobs.contains(mob) && seen.add(mob)) {
			out.add(mob);
		}
		if (mob.isVehicle()) {
			for (Entity rider : mob.getIndirectPassengers()) {
				if (rider instanceof Mob riderMob && mobs.contains(riderMob) && seen.add(riderMob)) {
					out.add(riderMob);
				}
			}
		}
	}
}
