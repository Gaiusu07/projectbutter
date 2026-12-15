package com.butter.mixin.visibility;

import com.butter.opt.visibility.SurfaceCaveCuller;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keeps {@link SurfaceCaveCuller}'s per-chunk surface floor in step with block changes. */
@Mixin(ClientLevel.class)
public class ClientLevelCaveCullInvalidateMixin {
	@Inject(method = "sendBlockUpdated", at = @At("HEAD"))
	private void butter$invalidateCaveFloor(BlockPos pos, BlockState oldState, BlockState newState, int flags, CallbackInfo ci) {
		if (oldState != newState) {
			SurfaceCaveCuller.getInstance().onBlockChanged(pos);
		}
	}
}
