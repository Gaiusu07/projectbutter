package com.butter.opt.server;

import com.butter.config.ButterConfigManager;
import net.fabricmc.loader.api.FabricLoader;

import java.util.Locale;

/**
 * Lets idle block entities sleep: their ticker stays in the level's list but its tick does
 * nothing until something can change the outcome. Follows Lithium's
 * {@code world.block_entity_ticking.sleeping}; stays off while Lithium is installed.
 *
 * <p>Asleep, a block entity is woken by: a block-state change at its position (vanilla rebinds the
 * ticker), {@code setChanged()}, an item put in or taken out, data loaded into it, or (chests and
 * shulker boxes) an open/close event. Only exact vanilla classes sleep, so a modded subclass that
 * adds its own work to the tick keeps ticking.
 */
public final class BlockEntitySleep {
	/** Visual Overhaul resends furnace and brewing stand items from their tick every 40 ticks. */
	private static final boolean VISUAL_OVERHAUL = FabricLoader.getInstance().isModLoaded("visualoverhaul");

	private static long sleeps;
	private static long skippedTicks;

	private BlockEntitySleep() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.server.sleepIdleBlockEntities && !ServerTweaks.LITHIUM;
	}

	/** Furnaces and brewing stands: their tick is also where Visual Overhaul syncs their items. */
	public static boolean canSleepProcessing() {
		return !VISUAL_OVERHAUL && isEnabled();
	}

	static void slept() {
		sleeps++;
	}

	public static void skippedTick() {
		skippedTicks++;
	}

	public static long[] beginBench() {
		return new long[]{sleeps, skippedTicks};
	}

	public static String statsText(long[] start) {
		if (ServerTweaks.LITHIUM) {
			return "Block entities dormindo -> feito pelo Lithium" + System.lineSeparator();
		}
		if (!isEnabled()) {
			return "Block entities dormindo -> desligado" + System.lineSeparator();
		}
		return String.format(Locale.ROOT, "Block entities dormindo -> %d adormeceram, %d ticks pulados%s%n",
			sleeps - start[0], skippedTicks - start[1],
			VISUAL_OVERHAUL ? " (fornalhas e suportes de poção acordados por causa do Visual Overhaul)" : "");
	}
}
