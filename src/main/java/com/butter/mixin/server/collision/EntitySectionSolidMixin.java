package com.butter.mixin.server.collision;

import com.butter.opt.server.ContainerEntityIndex;
import com.butter.opt.server.HopperSleep;
import com.butter.opt.server.SolidEntityIndex;
import com.butter.opt.server.SolidSection;
import net.minecraft.util.ClassInstanceMultiMap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.Visibility;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;

/**
 * Keeps, next to each entity section's storage, the lists of its entities that others can collide
 * with ({@link SolidEntityIndex}) and that are containers ({@link ContainerEntityIndex}). Every move
 * between sections goes through {@code add}/{@code remove}; both lists keep the storage's order.
 */
@Mixin(EntitySection.class)
public class EntitySectionSolidMixin implements SolidSection {
	@Shadow
	@Final
	private ClassInstanceMultiMap<EntityAccess> storage;

	@Unique
	private ArrayList<Entity> butter$solids;

	@Unique
	private ArrayList<Entity> butter$containers;

	@Override
	public List<Entity> butter$solids() {
		return this.butter$solids;
	}

	@Override
	public List<Entity> butter$containers() {
		return this.butter$containers;
	}

	@Inject(method = "add", at = @At("RETURN"))
	private void butter$track(EntityAccess access, CallbackInfo ci) {
		if (access instanceof Entity entity) {
			if (HopperSleep.sleepers != 0) {
				HopperSleep.onEntityBox(entity);
			}
			if (SolidEntityIndex.isTracking() && SolidEntityIndex.isSolid(entity)) {
				if (this.butter$solids == null) {
					this.butter$solids = new ArrayList<>(2);
				}
				this.butter$solids.add(entity);
			}
			if (ContainerEntityIndex.isContainer(entity)) {
				if (this.butter$containers == null) {
					this.butter$containers = new ArrayList<>(2);
				}
				this.butter$containers.add(entity);
			}
		}
	}

	@Inject(method = "remove", at = @At("RETURN"))
	private void butter$untrack(EntityAccess access, CallbackInfoReturnable<Boolean> cir) {
		if (cir.getReturnValueZ() && access instanceof Entity entity) {
			if (this.butter$solids != null) {
				this.butter$solids.remove(entity);
				if (this.butter$solids.isEmpty()) {
					this.butter$solids = null;
				}
			}
			if (this.butter$containers != null) {
				this.butter$containers.remove(entity);
				if (this.butter$containers.isEmpty()) {
					this.butter$containers = null;
				}
			}
		}
	}

	/** Entities of a section that becomes visible can now be found by hoppers: wake those nearby. */
	@Inject(method = "updateChunkStatus", at = @At("RETURN"))
	private void butter$wakeHoppersOnVisible(Visibility status, CallbackInfoReturnable<Visibility> cir) {
		if (HopperSleep.sleepers != 0 && status.isAccessible() && !cir.getReturnValue().isAccessible()) {
			for (EntityAccess access : this.storage) {
				if (access instanceof Entity entity) {
					HopperSleep.onEntityBox(entity);
				}
			}
		}
	}
}
