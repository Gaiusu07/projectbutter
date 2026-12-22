package com.butter.mixin.chunk;

import com.butter.opt.chunk.SectionCopyPool;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import java.util.Arrays;

/** Lets {@link SectionCopyPool} see whether a copy still equals the section it was taken from. */
@Mixin(PalettedContainer.class)
public class PalettedContainerCompareMixin<T> implements SectionCopyPool.ContentComparable {
	@Shadow
	private volatile PalettedContainer.Data<T> data;

	@Override
	public boolean butter$sameContent(PalettedContainer<?> copy) {
		PalettedContainer.Data<T> mine = data;
		PalettedContainer.Data<?> other = ((PalettedContainerCompareMixin<?>) (Object) copy).data;
		if (mine.storage().getBits() != other.storage().getBits()
			|| mine.storage().getClass() != other.storage().getClass()
			|| !Arrays.equals(mine.storage().getRaw(), other.storage().getRaw())) {
			return false;
		}
		Palette<T> palette = mine.palette();
		Palette<?> otherPalette = other.palette();
		if (palette == otherPalette) {
			return true;
		}
		int size = palette.getSize();
		// More than a section's own palette ever holds: the registry's, which is one shared object.
		if (palette.getClass() != otherPalette.getClass() || size != otherPalette.getSize() || size > 256) {
			return false;
		}
		for (int i = 0; i < size; i++) {
			if (palette.valueFor(i) != otherPalette.valueFor(i)) {
				return false;
			}
		}
		return true;
	}
}
