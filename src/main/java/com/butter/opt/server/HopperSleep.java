package com.butter.opt.server;

import com.butter.config.ButterConfigManager;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Idle hoppers sleep, after Lithium's sleeping hoppers, with vanilla's behavior.
 *
 * <p>An empty hopper with nothing above to pull from still searches, every tick, the block above for a
 * container and the space above for items and container minecarts. Once such a search finds nothing,
 * the hopper sleeps: it keeps counting its cooldown and stamping its tick time as vanilla does (another
 * hopper reads that time when it feeds this one), and skips only the search. It wakes, and searches that
 * same tick, when:
 * <ul>
 *   <li>it is no longer empty, its own block state changed (redstone, facing) or the block above changed
 *   (both checked every tick, at the cost of one block read);</li>
 *   <li>an item or a container entity moves, appears or loads anywhere near its pickup space
 *   (an entity's box only changes through {@code setBoundingBox}, which is watched);</li>
 *   <li>the option is turned off, or the hopper is removed.</li>
 * </ul>
 * It sleeps only when the block above has no block entity and is no composter-like holder, so the same
 * block above means no container above. Hoppers that hold items, or feed from a chest above, stay awake.
 */
public final class HopperSleep {
	/** Sleeping hoppers in all levels; entity watching costs nothing while this is zero. */
	public static int sleepers;

	private static long ticksSkipped;
	private static long sleeps;
	private static long failedTries;

	private HopperSleep() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.server.sleepIdleHoppers && !ServerTweaks.LITHIUM;
	}

	public static Long2ObjectOpenHashMap<HopperBlockEntity> sleepingIn(ServerLevel level) {
		return ((SleepingHopperLevel) level).butter$sleepingHoppers();
	}

	/** An entity's box was set or the entity became visible: wake the hoppers whose pickup space it may reach. */
	public static void onEntityBox(Entity entity) {
		if (sleepers == 0 || !(entity instanceof ItemEntity) && !ContainerEntityIndex.isContainer(entity)) {
			return;
		}
		if (entity.level() instanceof ServerLevel level) {
			wakeAround(level, entity.getBoundingBox());
		}
	}

	/**
	 * Wakes every sleeping hopper whose pickup space or container space could meet {@code box}: both lie
	 * in the hopper's own column, from a little above its base to two blocks up, so a hopper at
	 * {@code (x, y, z)} is a candidate when the box spans column {@code (x, z)} and rows {@code y..y+2}.
	 */
	static void wakeAround(ServerLevel level, AABB box) {
		Long2ObjectOpenHashMap<HopperBlockEntity> map = sleepingIn(level);
		if (map.isEmpty()) {
			return;
		}
		int x0 = Mth.floor(box.minX);
		int x1 = Mth.floor(box.maxX);
		int y0 = Mth.floor(box.minY) - 2;
		int y1 = Mth.floor(box.maxY);
		int z0 = Mth.floor(box.minZ);
		int z1 = Mth.floor(box.maxZ);
		long volume = (long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1);
		if (volume > 64) {
			List<HopperBlockEntity> hit = new ArrayList<>();
			for (HopperBlockEntity hopper : map.values()) {
				BlockPos pos = hopper.getBlockPos();
				if (pos.getX() >= x0 && pos.getX() <= x1 && pos.getY() >= y0 && pos.getY() <= y1 && pos.getZ() >= z0 && pos.getZ() <= z1) {
					hit.add(hopper);
				}
			}
			for (HopperBlockEntity hopper : hit) {
				((SleepingHopper) hopper).butter$wake();
			}
			return;
		}
		for (int x = x0; x <= x1; x++) {
			for (int z = z0; z <= z1; z++) {
				for (int y = y0; y <= y1; y++) {
					HopperBlockEntity hopper = map.get(BlockPos.asLong(x, y, z));
					if (hopper != null) {
						((SleepingHopper) hopper).butter$wake();
					}
				}
			}
		}
	}

	public static void skipped() {
		ticksSkipped++;
	}

	public static void slept() {
		sleeps++;
	}

	public static void failedTry() {
		failedTries++;
	}

	public static long[] beginBench() {
		return new long[]{ticksSkipped, sleeps, failedTries};
	}

	public static String statsText(long[] start) {
		if (ServerTweaks.LITHIUM) {
			return "Funis dormindo -> feito pelo Lithium" + System.lineSeparator();
		}
		if (!isEnabled()) {
			return "Funis dormindo -> desligado" + System.lineSeparator();
		}
		return String.format(Locale.ROOT, "Funis dormindo -> %d ticks de funil pulados, %d vezes dormiu, %d tentativas sem sucesso, %d dormindo agora%n",
			ticksSkipped - start[0], sleeps - start[1], failedTries - start[2], sleepers);
	}
}
