package com.butter.mixin.chunk;

import com.butter.config.ButterConfigManager;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PaletteResize;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * {@code reencodeContents} unpacks a section (4096 block ids, or 64 biome ids) into a new {@code int[]}, rewrites
 * the ids for another palette and hands the array to {@code new SimpleBitStorage(bits, size, int[])}, which packs it
 * and drops it. It runs every time a chunk section is saved or loaded with a repack, the largest vanilla allocation
 * while exploring. Butter keeps one array per size per thread and reuses it; the values written are the same.
 */
@Mixin(PalettedContainer.class)
public class PalettedContainerReencodeMixin {
	@Unique
	private static final ThreadLocal<int[]> BUTTER$SECTION_BUFFER = ThreadLocal.withInitial(() -> new int[4096]);

	@Unique
	private static final ThreadLocal<int[]> BUTTER$BIOME_BUFFER = ThreadLocal.withInitial(() -> new int[64]);

	@Inject(method = "reencodeContents", at = @At("HEAD"), cancellable = true, require = 0)
	private static <T> void butter$reencodeIntoReusedBuffer(BitStorage storage, Palette<T> oldPalette, Palette<T> newPalette, CallbackInfoReturnable<int[]> cir) {
		if (!ButterConfigManager.get().server.reusePaletteBuffers) {
			return;
		}
		int size = storage.getSize();
		int[] buffer;
		if (size == 4096) {
			buffer = BUTTER$SECTION_BUFFER.get();
		} else if (size == 64) {
			buffer = BUTTER$BIOME_BUFFER.get();
		} else {
			return;
		}
		storage.unpack(buffer);
		PaletteResize<T> dummyResizer = PaletteResize.noResizeExpected();
		int lastReadId = -1;
		int lastWrittenId = -1;
		for (int index = 0; index < size; index++) {
			int id = buffer[index];
			if (id != lastReadId) {
				lastReadId = id;
				lastWrittenId = newPalette.idFor(oldPalette.valueFor(id), dummyResizer);
			}
			buffer[index] = lastWrittenId;
		}
		cir.setReturnValue(buffer);
	}
}
