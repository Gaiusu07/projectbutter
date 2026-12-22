package com.butter.opt.server;

import com.butter.config.ButterConfigManager;
import net.fabricmc.loader.api.FabricLoader;

import java.util.Locale;

/**
 * Faster random ticks and weather checks, with vanilla's results. Off by default.
 *
 * <p><b>Random block ticks.</b> In each section that holds a randomly ticking block or fluid, vanilla picks
 * {@code randomTickSpeed} positions with the level's own number sequence, making a new {@code BlockPos}
 * for each one even when the block there does nothing (stone, air, dirt). Butter walks the same sequence
 * in a plain loop and makes a position only for a block or fluid that really ticks. Same positions, same
 * order, same random numbers. Skipped when Neruina is installed, since it guards each block tick.
 *
 * <p><b>Ice and snow.</b> About one chunk in 48 per tick checks whether the water at its surface freezes and,
 * when it rains, whether snow piles up. When it is not raining and the surface is not water, vanilla
 * computes the biome and its temperature for nothing; Butter ends there. Skipped when Streams Reflowing
 * is installed, since it lets other fluids freeze.
 */
public final class RandomTickTweaks {
	public static final boolean NERUINA = FabricLoader.getInstance().isModLoaded("neruina");
	public static final boolean STREAMS_REFLOWING = FabricLoader.getInstance().isModLoaded("streamsreflowing");

	private static long sectionsLooped;
	private static long positionsSkipped;
	private static long positionsTicked;
	private static long weatherSkipped;

	private RandomTickTweaks() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.server.fastRandomTicks && !ServerTweaks.LITHIUM;
	}

	public static boolean loopEnabled() {
		return !NERUINA && isEnabled();
	}

	public static boolean weatherEnabled() {
		return !STREAMS_REFLOWING && isEnabled();
	}

	public static void section(int ticked, int skipped) {
		sectionsLooped++;
		positionsTicked += ticked;
		positionsSkipped += skipped;
	}

	public static void weatherSkip() {
		weatherSkipped++;
	}

	public static long[] beginBench() {
		return new long[]{sectionsLooped, positionsTicked, positionsSkipped, weatherSkipped};
	}

	public static String statsText(long[] start) {
		if (ServerTweaks.LITHIUM) {
			return "Random ticks -> done by Lithium" + System.lineSeparator();
		}
		if (!isEnabled()) {
			return "Random ticks -> off" + System.lineSeparator();
		}
		String loop = NERUINA ? "loop skipped (Neruina)" : String.format(Locale.ROOT, "%d sections, %d positions that ticked, %d without creating a position",
			sectionsLooped - start[0], positionsTicked - start[1], positionsSkipped - start[2]);
		String weather = STREAMS_REFLOWING ? "weather skipped (Streams Reflowing)" : String.format(Locale.ROOT, "%d ice/snow checks ended early",
			weatherSkipped - start[3]);
		return "Random ticks -> " + loop + "; " + weather + System.lineSeparator();
	}
}
