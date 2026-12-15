package com.butter.mixin;

import com.butter.config.ButterConfigManager;
import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Vanilla re-checks every entry of the rotating section grid (65 x 65 x height at view distance
 * 32, ~100k scattered objects, twice per camera section change: render and extraction) to find
 * the few whose position changed. When the centre moves by less than the grid width, only the
 * columns and rows entering the grid change: this walks just those, with vanilla's own compare and
 * set, so the grid ends exactly as vanilla leaves it. Larger jumps use vanilla's full pass.
 */
@Mixin(value = RotatingSectionStorage.class, priority = 1100)
public abstract class RotatingSectionStorageMixin<T extends RotatingSectionStorage.Value> {
	@Shadow
	private SectionPos centerSectionPos;

	@Shadow
	@Final
	private int radius;

	@Shadow
	@Final
	private int minY;

	@Shadow
	@Final
	private int maxY;

	@Shadow
	@Final
	private int sectionGridSizeXZ;

	@Shadow
	public abstract T getValue(int x, int y, int z);

	@Inject(method = "repositionCenter", at = @At("HEAD"), cancellable = true)
	private void butter$repositionStrips(SectionPos next, CallbackInfoReturnable<Boolean> cir) {
		SectionPos prev = centerSectionPos;
		if (prev == null || next == null || next.equals(prev) || !ButterConfigManager.get().general.modEnabled) {
			return;
		}
		int size = sectionGridSizeXZ;
		// long: the initial centre is a sentinel at Integer.MIN_VALUE.
		long dx = (long) next.x() - prev.x();
		long dz = (long) next.z() - prev.z();
		if (Math.abs(dx) >= size || Math.abs(dz) >= size) {
			return;
		}
		int oldMinX = prev.x() - radius;
		int oldMinZ = prev.z() - radius;
		int newMinX = next.x() - radius;
		int newMinZ = next.z() - radius;
		int oldMaxX = oldMinX + size - 1;
		int oldMaxZ = oldMinZ + size - 1;
		// getValue reads through the new centre from here on.
		centerSectionPos = next;
		for (int x = newMinX; x < newMinX + size; x++) {
			boolean xIsNew = x < oldMinX || x > oldMaxX;
			for (int z = newMinZ; z < newMinZ + size; z++) {
				if (!xIsNew && z >= oldMinZ && z <= oldMaxZ) {
					continue;
				}
				for (int y = minY; y <= maxY; y++) {
					T value = getValue(x, y, z);
					if (value == null) {
						continue;
					}
					long expected = SectionPos.asLong(x, y, z);
					if (value.getSectionNode() != expected) {
						value.setSectionNode(expected);
					}
				}
			}
		}
		cir.setReturnValue(true);
	}
}
