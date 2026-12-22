package com.butter.opt.chunk.cache;

import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ColorResolver;

/**
 * Implemented by {@code RenderSectionRegion}: a biome colour straight from the level, skipping the
 * region's own per-column table (the section snapshot already keeps one).
 */
public interface SliceReads {
	int butter$levelTint(BlockPos pos, ColorResolver resolver);

	/** Stable number of a vanilla colour resolver, or -1 for one of a mod. */
	static int resolverId(ColorResolver resolver) {
		if (resolver == BiomeColors.GRASS_COLOR_RESOLVER) {
			return 0;
		}
		if (resolver == BiomeColors.FOLIAGE_COLOR_RESOLVER) {
			return 1;
		}
		if (resolver == BiomeColors.DRY_FOLIAGE_COLOR_RESOLVER) {
			return 2;
		}
		return resolver == BiomeColors.WATER_COLOR_RESOLVER ? 3 : -1;
	}

	static ColorResolver resolver(int id) {
		return switch (id) {
			case 0 -> BiomeColors.GRASS_COLOR_RESOLVER;
			case 1 -> BiomeColors.FOLIAGE_COLOR_RESOLVER;
			case 2 -> BiomeColors.DRY_FOLIAGE_COLOR_RESOLVER;
			case 3 -> BiomeColors.WATER_COLOR_RESOLVER;
			default -> null;
		};
	}
}
