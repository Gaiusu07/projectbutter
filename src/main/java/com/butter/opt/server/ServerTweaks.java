package com.butter.opt.server;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import net.fabricmc.loader.api.FabricLoader;

import java.util.Locale;

/**
 * Switches and counters for the optimizations that run inside the integrated (singleplayer)
 * server. Each one keeps vanilla behaviour and follows a Lithium optimization of the same name, so
 * all of them stay off while Lithium is installed.
 *
 * <p>Counters are written on the server thread (and, for chunk locks, on world-generation threads)
 * and read by the bench on the render thread; an off-by-a-few reading there is fine.
 */
public final class ServerTweaks {
	public static final boolean LITHIUM = FabricLoader.getInstance().isModLoaded("lithium");

	/** 0 = not decided yet, 1 = skip chunk-section locks, 2 = keep them. Fixed once decided. */
	private static volatile int noLocks;

	private static long blockUpdates;
	private static long mobsVanilla;
	private static long mobsChecked;
	private static long poiScansSkipped;
	private static long tickListClones;

	private ServerTweaks() {
	}

	private static ButterConfig.ServerSettings settings() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && !LITHIUM ? config.server : null;
	}

	/**
	 * Whether chunk sections skip their debug locks. Decided on first use (when the first chunk is
	 * touched, after the config has loaded) and kept for the whole session, so every lock that was
	 * skipped is also skipped on release.
	 */
	public static boolean skipChunkLocks() {
		int state = noLocks;
		if (state == 0) {
			var s = settings();
			state = s != null && s.skipChunkSectionLocks ? 1 : 2;
			noLocks = state;
		}
		return state == 1;
	}

	public static boolean trackIdleNavigation() {
		var s = settings();
		return s != null && s.skipIdleNavigationChecks;
	}

	public static boolean skipUselessPoiScans() {
		var s = settings();
		return s != null && s.skipUselessVillagerPoiScans;
	}

	public static boolean cloneTickList() {
		var s = settings();
		return s != null && s.fastEntityTickList;
	}

	public static void navigationUpdate(int vanillaMobs, int checkedMobs) {
		blockUpdates++;
		mobsVanilla += vanillaMobs;
		mobsChecked += checkedMobs;
	}

	public static void poiScanSkipped() {
		poiScansSkipped++;
	}

	public static void tickListCloned() {
		tickListClones++;
	}

	public static long[] beginBench() {
		return new long[]{blockUpdates, mobsVanilla, mobsChecked, poiScansSkipped, tickListClones};
	}

	public static String statsText(long[] start) {
		if (LITHIUM) {
			return "Servidor integrado -> feito pelo Lithium" + System.lineSeparator();
		}
		if (settings() == null) {
			return "Servidor integrado -> desligado" + System.lineSeparator();
		}
		long updates = blockUpdates - start[0];
		long vanilla = mobsVanilla - start[1];
		long checked = mobsChecked - start[2];
		return String.format(Locale.ROOT,
			"Servidor integrado -> travas de chunk %s; %d atualizações de bloco checaram %d mobs em vez de %d; %d buscas de POI de aldeão puladas; %d cópias rápidas da lista de entidades%n",
			noLocks == 1 ? "desligadas" : (noLocks == 2 ? "mantidas" : "ainda não usadas"),
			updates, checked, vanilla, poiScansSkipped - start[3], tickListClones - start[4]);
	}
}
