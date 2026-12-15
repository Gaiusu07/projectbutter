package com.butter.mixin.render;

import com.butter.opt.render.shadow.EntityShadows;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Shadow pieces from per-position block and light answers shared for a tick ({@link EntityShadows}). */
@Mixin(EntityRenderer.class)
public class EntityShadowExtractMixin {
	@Inject(method = "extractShadowPiece", at = @At("HEAD"), cancellable = true)
	private void butter$cachedShadowPiece(EntityRenderState state, Level level, float pow, BlockPos.MutableBlockPos pos, ChunkAccess chunk, CallbackInfo ci) {
		if (EntityShadows.extractPiece(state, level, pow, pos, chunk)) {
			ci.cancel();
		}
	}
}
