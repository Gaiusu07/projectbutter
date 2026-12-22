package com.butter.mixin.chunk;

import com.butter.opt.chunk.BiomeColorBlend;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ColorResolver;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Averages biome colours through {@link BiomeColorBlend}, and drops what it remembers when vanilla drops its own. */
@Mixin(ClientLevel.class)
public class ClientLevelBiomeBlendMixin {
	@WrapMethod(method = "calculateBlockTint")
	private int butter$blendBiomeColors(BlockPos pos, ColorResolver resolver, Operation<Integer> original) {
		int radius;
		if (!BiomeColorBlend.isEnabled() || (radius = Minecraft.getInstance().options.biomeBlendRadius().get()) <= 0) {
			return original.call(pos, resolver);
		}
		return BiomeColorBlend.blend((ClientLevel) (Object) this, pos, resolver, radius);
	}

	/** Before vanilla clears its colours, so none computed from the old biomes can be stored after. */
	@Inject(method = "onChunkLoaded", at = @At("HEAD"))
	private void butter$chunkBiomesLoaded(ChunkPos pos, CallbackInfo ci) {
		BiomeColorBlend.invalidate();
	}

	@Inject(method = "clearTintCaches", at = @At("HEAD"))
	private void butter$tintsCleared(CallbackInfo ci) {
		BiomeColorBlend.invalidate();
	}
}
