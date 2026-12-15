package com.butter.opt.server;

import com.butter.config.ButterConfigManager;

import java.util.Locale;

/**
 * Faster merging of item entities on the ground, with vanilla's results.
 *
 * <p>Every item that is not a full stack looks for neighbours to merge with: every 2 ticks while it moves,
 * every 40 while it rests. Vanilla collects every mergeable item in reach, whatever it is, then compares
 * each one: in a mixed pile (TNT mining, mob farms) most of that work is for items that can never merge.
 * Butter first checks that the neighbour holds the same item. Two different items can never merge, and an
 * item entity's item never changes while it merges, so the same neighbours merge in the same order.
 */
public final class ItemMergeTweaks {
	private static long searches;
	private static long neighboursSkipped;

	private ItemMergeTweaks() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.server.fastItemMerging && !ServerTweaks.LITHIUM;
	}

	public static void search() {
		searches++;
	}

	public static void skipped() {
		neighboursSkipped++;
	}

	public static long[] beginBench() {
		return new long[]{searches, neighboursSkipped};
	}

	public static String statsText(long[] start) {
		if (ServerTweaks.LITHIUM) {
			return "Junção de itens -> feito pelo Lithium" + System.lineSeparator();
		}
		if (!isEnabled()) {
			return "Junção de itens -> desligado" + System.lineSeparator();
		}
		return String.format(Locale.ROOT, "Junção de itens -> %d buscas, %d vizinhos de outro item descartados cedo%n",
			searches - start[0], neighboursSkipped - start[1]);
	}
}
