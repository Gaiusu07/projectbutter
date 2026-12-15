package com.butter.mixin.visibility;

import com.butter.opt.visibility.BitwiseVisibilityMask;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;

/**
 * Mirrors {@link VisibilitySet} state into a single 64-bit {@code long} bitmask for
 * branchless O(1) face-to-face visibility checks without {@code BitSet} indirection.
 */
@Mixin(value = VisibilitySet.class, priority = 1150)
public class VisibilitySetBitmaskMixin implements BitwiseVisibilityMask.Holder {
	@Unique
	private long butter$bitmask = 0L;

	@Override
	public long butter$getVisibilityBitmask() {
		return butter$bitmask;
	}

	@Override
	public void butter$setVisibilityBitmask(long mask) {
		this.butter$bitmask = mask;
		VisibilitySet self = (VisibilitySet) (Object) this;
		if (mask == BitwiseVisibilityMask.ALL_VISIBLE_MASK) {
			self.setAll(true);
			return;
		}
		self.setAll(false);
		if (mask == BitwiseVisibilityMask.NONE_VISIBLE_MASK) {
			return;
		}
		net.minecraft.core.Direction[] dirs = net.minecraft.core.Direction.values();
		for (int i = 0; i < dirs.length; i++) {
			net.minecraft.core.Direction from = dirs[i];
			for (int j = i + 1; j < dirs.length; j++) {
				net.minecraft.core.Direction to = dirs[j];
				if (BitwiseVisibilityMask.canSee(mask, from, to)) {
					self.set(from, to, true);
				}
			}
		}
	}

	@Inject(method = "add", at = @At("TAIL"))
	private void butter$onAdd(Set<Direction> dirs, CallbackInfo ci) {
		if (dirs == null || dirs.isEmpty()) {
			return;
		}
		long bits = butter$bitmask;
		for (Direction from : dirs) {
			if (from == null) {
				continue;
			}
			for (Direction to : dirs) {
				if (to == null) {
					continue;
				}
				bits |= BitwiseVisibilityMask.bit(from, to);
			}
		}
		butter$bitmask = bits;
	}

	@Inject(method = "set", at = @At("TAIL"))
	private void butter$onSet(Direction from, Direction to, boolean visible, CallbackInfo ci) {
		if (from == null || to == null) {
			return;
		}
		long mask = BitwiseVisibilityMask.pairMask(from, to);
		if (visible) {
			butter$bitmask |= mask;
		} else {
			butter$bitmask &= ~mask;
		}
	}

	@Inject(method = "setAll", at = @At("TAIL"))
	private void butter$onSetAll(boolean visible, CallbackInfo ci) {
		butter$bitmask = visible ? BitwiseVisibilityMask.ALL_VISIBLE_MASK : BitwiseVisibilityMask.NONE_VISIBLE_MASK;
	}

	@Inject(method = "visibilityBetween", at = @At("HEAD"), cancellable = true)
	private void butter$fastVisibilityBetween(
		Direction from,
		Direction to,
		CallbackInfoReturnable<Boolean> cir
	) {
		if (from != null && to != null && BitwiseVisibilityMask.isEnabled()) {
			cir.setReturnValue(BitwiseVisibilityMask.canSee(butter$bitmask, from, to));
		}
	}
}
