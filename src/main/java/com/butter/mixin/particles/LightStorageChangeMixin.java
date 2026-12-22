package com.butter.mixin.particles;

import com.butter.opt.particles.ParticleBlocks;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The light the client reads from was replaced by a newer copy. */
@Mixin(LayerLightSectionStorage.class)
public abstract class LightStorageChangeMixin {
	@Shadow
	@Final
	protected LightChunkGetter chunkSource;

	@Inject(method = "swapSectionMap", at = @At(value = "FIELD", opcode = Opcodes.PUTFIELD, shift = At.Shift.AFTER,
		target = "Lnet/minecraft/world/level/lighting/LayerLightSectionStorage;visibleSectionData:Lnet/minecraft/world/level/lighting/DataLayerStorageMap;"))
	private void butter$onNewLight(CallbackInfo ci) {
		if (this.chunkSource instanceof ClientChunkCache) {
			ParticleBlocks.onLightChanged();
		}
	}
}
