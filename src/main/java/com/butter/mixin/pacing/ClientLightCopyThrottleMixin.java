package com.butter.mixin.pacing;

import com.butter.config.ButterConfigManager;
import com.butter.opt.pacing.ClientLightBudget;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * After any light change the client copies its whole sky and block light maps (every loaded section) so mesh
 * builders on other threads read a stable copy; with chunks arriving that is a copy of both maps every frame
 * (it showed up as {@code SkyDataLayerStorageMap.copy} and {@code Long2ObjectOpenHashMap.clone} in slow frames, and
 * as garbage for the GC). On the client the copy, and the section rebuilds it announces, now happen at most once per
 * game tick (50 ms); changes in between are carried by the next copy, since the client runs this every frame.
 * Deviation from vanilla: a light change can reach the meshes up to 50 ms later. Not after a block change: then the
 * section would be rebuilt with the old light and again 50 ms later, twice the work and a flash of wrong light, so
 * the copy is made at once and the block and its light reach the meshes together, as in vanilla. Copies are cheap
 * since the light maps are copied by parts. The server is untouched.
 */
@Mixin(LayerLightSectionStorage.class)
public abstract class ClientLightCopyThrottleMixin {
	@Unique
	private static final long BUTTER_MIN_INTERVAL_NANOS = 50_000_000L;

	@Shadow
	@Final
	protected LightChunkGetter chunkSource;

	@Shadow
	@Final
	protected LongSet changedSections;

	@Unique
	private long butter$lastCopyNanos;

	@Inject(method = "swapSectionMap", at = @At("HEAD"), cancellable = true)
	private void butter$throttleClientCopy(CallbackInfo ci) {
		if (changedSections.isEmpty() || !(chunkSource instanceof ClientChunkCache)
			|| !ButterConfigManager.get().pacing.clientLightCopyThrottle || !ButterConfigManager.get().general.modEnabled) {
			return;
		}
		long now = System.nanoTime();
		if (now - butter$lastCopyNanos < BUTTER_MIN_INTERVAL_NANOS && ClientLightBudget.lastBlockChangeNanos() <= butter$lastCopyNanos) {
			ci.cancel();
			return;
		}
		butter$lastCopyNanos = now;
	}
}
