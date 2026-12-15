package com.butter.mixin.modpack;

import com.butter.core.ButterClientMod;
import com.butter.opt.modpack.ModelStateInterner;
import net.minecraft.world.level.block.state.StateHolder;
import net.minecraft.world.level.block.state.properties.Property;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Interns identical immutable property-key and property-value arrays inside
 * {@link StateHolder} to curb memory overhead in modpacks with thousands of blocks.
 */
@Mixin(value = StateHolder.class, priority = 1200)
public abstract class StateHolderInternMixin {
	@Shadow
	@Final
	@Mutable
	private Property<?>[] propertyKeys;

	@Shadow
	@Final
	@Mutable
	private Comparable<?>[] propertyValues;

	@Inject(method = "<init>", at = @At("TAIL"))
	private void butter$internStateArrays(
		Object owner,
		Property<?>[] propertyKeys,
		Comparable<?>[] propertyValues,
		CallbackInfo ci
	) {
		try {
			ModelStateInterner interner = ModelStateInterner.getInstance();
			if (!interner.isEnabled()) {
				return;
			}
			this.propertyKeys = interner.internPropertyKeys(this.propertyKeys);
			this.propertyValues = interner.internPropertyValues(this.propertyValues);
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] StateHolder interning fallback triggered.", t);
		}
	}
}
