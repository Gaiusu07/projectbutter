package com.butter.opt.server;

import com.butter.config.ButterConfigManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.ai.goal.RemoveBlockGoal;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.util.Locale;

/**
 * Faster mob goals, with vanilla's results.
 *
 * <p><b>Block search of {@code RemoveBlockGoal}.</b> Zombies, husks and zombie villagers look for turtle
 * eggs to trample every 10 to 20 seconds, walking up to 47 x 7 x 47 positions around them (about 15 000)
 * and reading each block. The answer is almost always "none". Before the walk, Butter asks the palette of
 * each chunk section the search can reach whether it holds that block at all; if none does (and a chunk
 * that is not loaded counts as none, as in vanilla), the search returns "not found" at once. Otherwise
 * vanilla's walk runs unchanged, so the egg it picks and its order are the same.
 */
public final class GoalTweaks {
	private static final ClassValue<Boolean> VANILLA_TARGET_CHECK = new ClassValue<>() {
		@Override
		protected Boolean computeValue(Class<?> type) {
			for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
				try {
					c.getDeclaredMethod("isValidTarget", LevelReader.class, BlockPos.class);
					return c == RemoveBlockGoal.class;
				} catch (NoSuchMethodException ignored) {
				} catch (Throwable t) {
					return false;
				}
			}
			return false;
		}
	};

	private static long searchesSkipped;
	private static long searchesWalked;

	private GoalTweaks() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.server.fastMobGoals && !ServerTweaks.LITHIUM;
	}

	/** Whether this goal still uses {@code RemoveBlockGoal}'s own target check (the one this shortcut knows). */
	public static boolean usesVanillaCheck(Object goal) {
		return VANILLA_TARGET_CHECK.get(goal.getClass());
	}

	/**
	 * True when no chunk section within reach of the search may hold {@code block}. The search visits x and z
	 * offsets within {@code range - 1} and y offsets {@code k - 1} for k from {@code min(start, -vertical)} to {@code vertical}.
	 */
	public static boolean surelyAbsent(Level level, BlockPos center, int range, int vertical, int start, Block block) {
		if (level.isDebug()) {
			return false;
		}
		int reach = Math.max(range - 1, 0);
		int minX = center.getX() - reach;
		int maxX = center.getX() + reach;
		int minZ = center.getZ() - reach;
		int maxZ = center.getZ() + reach;
		int minY = center.getY() + Math.min(start, -vertical) - 1;
		int maxY = center.getY() + vertical - 1;
		int minSection = Math.max(SectionPos.blockToSectionCoord(minY), level.getMinSectionY());
		int maxSection = Math.min(SectionPos.blockToSectionCoord(maxY), level.getMaxSectionY());
		for (int cx = SectionPos.blockToSectionCoord(minX); cx <= SectionPos.blockToSectionCoord(maxX); cx++) {
			for (int cz = SectionPos.blockToSectionCoord(minZ); cz <= SectionPos.blockToSectionCoord(maxZ); cz++) {
				ChunkAccess chunk = level.getChunk(cx, cz, ChunkStatus.FULL, false);
				if (chunk == null) {
					continue;
				}
				LevelChunkSection[] sections = chunk.getSections();
				for (int sy = minSection; sy <= maxSection; sy++) {
					int index = chunk.getSectionIndexFromSectionY(sy);
					if (index < 0 || index >= sections.length) {
						continue;
					}
					LevelChunkSection section = sections[index];
					if (!section.hasOnlyAir() && section.maybeHas(state -> state.is(block))) {
						searchesWalked++;
						return false;
					}
				}
			}
		}
		searchesSkipped++;
		return true;
	}

	public static long[] beginBench() {
		return new long[]{searchesSkipped, searchesWalked};
	}

	public static String statsText(long[] start) {
		if (ServerTweaks.LITHIUM) {
			return "Goals dos mobs -> feito pelo Lithium" + System.lineSeparator();
		}
		if (!isEnabled()) {
			return "Goals dos mobs -> desligado" + System.lineSeparator();
		}
		return String.format(Locale.ROOT, "Goals dos mobs -> buscas de ovo de tartaruga: %d puladas, %d pelo vanilla%n",
			searchesSkipped - start[0], searchesWalked - start[1]);
	}
}
