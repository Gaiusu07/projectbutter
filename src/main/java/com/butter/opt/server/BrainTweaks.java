package com.butter.opt.server;

import com.butter.config.ButterConfigManager;

import java.util.Locale;

/**
 * Faster mob brains (villagers, piglins, hoglins, axolotls, goats, frogs, camels, sniffers, allays,
 * wardens, breezes, armadillos...), after Lithium's {@code ai.task.launch} and
 * {@code ai.task.replace_streams}, with vanilla's order and results.
 *
 * <p><b>Flat behavior table.</b> Every tick each brain walks a map of priorities, each a map of
 * activities, each a set of behaviors, twice: once to start the stopped behaviors of the active
 * activities, once to collect the running ones. Butter keeps the same table as flat arrays, built in
 * the map's own iteration order and rebuilt whenever {@code addActivity} or {@code removeAllBehaviors}
 * changes it (the only writers; the constructor goes through {@code addActivity}). Whether an activity
 * is active is still asked live for each group, as vanilla asks it, so an activity switched by a
 * behavior during the loop is seen at the same point.
 *
 * <p><b>Behavior groups without streams.</b> The groups brains use to idle, work and play
 * ({@code GateBehavior}: "run one of" and "try all of") build two or three streams per tick each.
 * Butter walks the same list with plain loops, checking each status at the same moment the stream
 * would, and stopping at the same element.
 */
public final class BrainTweaks {
	private static long brainTicks;
	private static long groupCalls;

	private BrainTweaks() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.server.fastMobBrains && !ServerTweaks.LITHIUM;
	}

	public static void brainTick() {
		brainTicks++;
	}

	public static void groupCall() {
		groupCalls++;
	}

	public static long[] beginBench() {
		return new long[]{brainTicks, groupCalls};
	}

	public static String statsText(long[] start) {
		if (ServerTweaks.LITHIUM) {
			return "Cérebros dos mobs -> feito pelo Lithium" + System.lineSeparator();
		}
		if (!isEnabled()) {
			return "Cérebros dos mobs -> desligado" + System.lineSeparator();
		}
		return String.format(Locale.ROOT, "Cérebros dos mobs -> %d passos de cérebro pela tabela plana, %d grupos de comportamento sem streams%n",
			brainTicks - start[0], groupCalls - start[1]);
	}
}
