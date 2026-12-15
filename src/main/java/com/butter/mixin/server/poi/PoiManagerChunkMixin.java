package com.butter.mixin.server.poi;

import com.butter.opt.server.PoiTweaks;
import net.minecraft.core.Holder;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Predicate;
import java.util.stream.Stream;

/** {@code getInChunk} visits only the sections that exist ({@link PoiTweaks}); every POI search goes through it. */
@Mixin(PoiManager.class)
public abstract class PoiManagerChunkMixin {
	@Inject(method = "getInChunk", at = @At("HEAD"), cancellable = true)
	private void butter$inChunk(Predicate<Holder<PoiType>> type, ChunkPos pos, PoiManager.Occupancy occupancy, CallbackInfoReturnable<Stream<PoiRecord>> cir) {
		if (!PoiTweaks.isEnabled()) {
			return;
		}
		Stream<PoiRecord> fast = PoiTweaks.inChunk((PoiManager) (Object) this, type, pos.x(), pos.z(), occupancy);
		if (fast != null) {
			cir.setReturnValue(fast);
		}
	}
}
