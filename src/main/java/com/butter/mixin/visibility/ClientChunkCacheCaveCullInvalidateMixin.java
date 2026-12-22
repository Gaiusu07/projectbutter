package com.butter.mixin.visibility;

import com.butter.opt.entities.WallCuller;
import com.butter.opt.particles.ParticleBlocks;
import com.butter.opt.visibility.SurfaceCaveCuller;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A chunk (re)loaded from the network: forget its cached surface floor and what its old blocks hid. */
@Mixin(ClientChunkCache.class)
public class ClientChunkCacheCaveCullInvalidateMixin {
	@Inject(method = "replaceWithPacketData", at = @At("RETURN"))
	private void butter$invalidateCaveFloor(int x, int z, ClientboundLevelChunkPacketData data, CallbackInfoReturnable<LevelChunk> cir) {
		SurfaceCaveCuller.getInstance().onChunkReplaced(x, z);
		WallCuller.getInstance().onBlocksOpened();
		ParticleBlocks.onLightChanged();
		com.butter.opt.chunk.cache.SectionMeshCache.getInstance().onChunkLoaded(x, z);
	}
}
