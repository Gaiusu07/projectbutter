package com.butter.mixin.modpack;

import com.butter.core.ButterClientMod;
import com.butter.opt.modpack.SectionRebuildDebouncer;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Debounces rapid visual chunk rebuild requests from {@link ClientLevel#setBlocksDirty}
 * for high-frequency modded machines, cables, pipes, and fluids.
 */
@Mixin(value = ClientLevel.class, priority = 1100)
public class ClientLevelRebuildDebounceMixin {
	@Inject(method = "setBlocksDirty", at = @At("HEAD"), cancellable = true)
	private void butter$debounceSetBlocksDirty(
		BlockPos pos,
		BlockState oldState,
		BlockState newState,
		CallbackInfo ci
	) {
		try {
			if (SectionRebuildDebouncer.getInstance().shouldDeferBlockDirty(
				(ClientLevel) (Object) this,
				pos,
				oldState,
				newState
			)) {
				ci.cancel();
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Section rebuild debounce fallback triggered.", t);
		}
	}

	@Inject(method = "setSectionDirtyWithNeighbors", at = @At("HEAD"), cancellable = true)
	private void butter$debounceSectionDirtyWithNeighbors(int sx, int sy, int sz, CallbackInfo ci) {
		try {
			if (SectionRebuildDebouncer.getInstance().shouldDeferSectionDirty(
				(ClientLevel) (Object) this,
				sx,
				sy,
				sz
			)) {
				ci.cancel();
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Section dirty debounce fallback triggered.", t);
		}
	}
}
