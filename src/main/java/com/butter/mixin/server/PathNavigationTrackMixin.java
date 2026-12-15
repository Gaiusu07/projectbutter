package com.butter.mixin.server;

import com.butter.opt.server.NavigatingLevel;
import com.butter.opt.server.TrackedNavigation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.pathfinder.Path;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Keeps the level's set of navigations that hold a path up to date (see
 * {@code ServerLevelNavigationMixin}). Every write of {@code path} in vanilla is in this class; the
 * check at the start of {@code tick} also catches a mod that writes it from elsewhere.
 */
@Mixin(PathNavigation.class)
public class PathNavigationTrackMixin implements TrackedNavigation {
	@Shadow
	protected Path path;

	@Shadow
	@Final
	protected Level level;

	@Unique
	private boolean butter$tracked;

	@Inject(method = {"recomputePath", "moveTo(Lnet/minecraft/world/level/pathfinder/Path;D)Z", "stop"},
		at = @At(value = "FIELD", target = "Lnet/minecraft/world/entity/ai/navigation/PathNavigation;path:Lnet/minecraft/world/level/pathfinder/Path;",
			opcode = Opcodes.PUTFIELD, shift = At.Shift.AFTER))
	private void butter$pathWritten(CallbackInfo ci) {
		butter$sync();
	}

	@Inject(method = "tick", at = @At("HEAD"))
	private void butter$tick(CallbackInfo ci) {
		if ((this.path != null) != this.butter$tracked) {
			butter$sync();
		}
	}

	@Override
	public void butter$untrack() {
		this.butter$tracked = false;
	}

	@Unique
	private void butter$sync() {
		if (!(this.level instanceof NavigatingLevel navigating)) {
			return;
		}
		boolean active = this.path != null;
		if (active == this.butter$tracked) {
			return;
		}
		this.butter$tracked = active;
		PathNavigation self = (PathNavigation) (Object) this;
		if (active) {
			navigating.butter$activeNavigations().add(self);
		} else {
			navigating.butter$activeNavigations().remove(self);
		}
	}
}
