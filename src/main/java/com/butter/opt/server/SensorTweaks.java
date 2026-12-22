package com.butter.opt.server;

import com.butter.config.ButterConfigManager;

import java.util.Locale;

/**
 * Faster mob sensors, with vanilla's results.
 *
 * <ul>
 * <li><b>Players and tempting players</b> (almost every mob with a brain): plain loops instead of
 * three to five streams per scan. Same filters, same stable distance order, same list kinds.</li>
 * <li><b>Wanted items</b> (villagers, piglins, allays): vanilla sorts every item within 32 blocks by
 * distance and then looks for the first one the mob wants. Butter drops the unwanted ones first and
 * sorts only the rest; a stable sort keeps the same order, so the same item wins. Next to an item farm
 * that is a sort of a handful instead of hundreds.</li>
 * <li><b>Secondary job site</b> (villagers): every 40 ticks each villager reads 405 blocks around it
 * looking for its profession's second block. Only farmers have one; for every other villager the
 * answer is always "none", so Butter writes that directly.</li>
 * </ul>
 */
public final class SensorTweaks {
	private static long playerScans;
	private static long itemsDropped;
	private static long itemsKept;
	private static long jobScansSkipped;

	private SensorTweaks() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.server.fastSensors && !ServerTweaks.LITHIUM;
	}

	public static void playerScan() {
		playerScans++;
	}

	public static void items(int kept, int dropped) {
		itemsKept += kept;
		itemsDropped += dropped;
	}

	public static void jobScanSkipped() {
		jobScansSkipped++;
	}

	public static long[] beginBench() {
		return new long[]{playerScans, itemsKept, itemsDropped, jobScansSkipped};
	}

	public static String statsText(long[] start) {
		if (ServerTweaks.LITHIUM) {
			return "Mob sensors -> off (Lithium installed)" + System.lineSeparator();
		}
		if (!isEnabled()) {
			return "Mob sensors -> off" + System.lineSeparator();
		}
		return String.format(Locale.ROOT, "Mob sensors -> %d player searches without streams, items: %d sorted and %d ruled out before, %d secondary job site scans skipped%n",
			playerScans - start[0], itemsKept - start[1], itemsDropped - start[2], jobScansSkipped - start[3]);
	}
}
