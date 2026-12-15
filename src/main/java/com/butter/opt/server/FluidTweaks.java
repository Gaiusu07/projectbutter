package com.butter.opt.server;

import com.butter.config.ButterConfigManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;

import java.util.Locale;

/**
 * Faster fluid spreading, with vanilla's results.
 *
 * <p>When water or lava flows sideways, vanilla looks for the nearest way down in each direction it
 * can go: a depth-first search up to 4 blocks out (2 for lava in the Overworld) that tries the three
 * other directions at every step. The same block is reached again and again by different paths at
 * the same distance and from the same side, and each time the whole branch past it is searched once
 * more. Nothing in the world changes during one spread, so Butter remembers each branch's answer
 * (where, how far, from which side) for the rest of that spread. Same answer, same flow.
 */
public final class FluidTweaks {
	private static final ClassValue<Boolean> VANILLA_SEARCH = new ClassValue<>() {
		@Override
		protected Boolean computeValue(Class<?> type) {
			for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
				try {
					for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
						Class<?>[] p = m.getParameterTypes();
						if (m.getName().equals("getSlopeDistance") && p.length == 6 && p[0] == LevelReader.class
							&& p[1] == BlockPos.class && p[2] == int.class && p[3] == Direction.class && p[4] == BlockState.class) {
							return c == FlowingFluid.class;
						}
					}
				} catch (Throwable t) {
					return false;
				}
			}
			return false;
		}
	};

	private static long searched;
	private static long remembered;

	private FluidTweaks() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.server.fastFluids && !ServerTweaks.LITHIUM;
	}

	/** Whether this fluid still uses vanilla's slope search (the one whose answers can be remembered). */
	public static boolean usesVanillaSearch(Object fluid) {
		return VANILLA_SEARCH.get(fluid.getClass());
	}

	public static void searched() {
		searched++;
	}

	public static void remembered() {
		remembered++;
	}

	public static long[] beginBench() {
		return new long[]{searched, remembered};
	}

	public static String statsText(long[] start) {
		if (ServerTweaks.LITHIUM) {
			return "Fluidos -> feito pelo Lithium" + System.lineSeparator();
		}
		if (!isEnabled()) {
			return "Fluidos -> desligado" + System.lineSeparator();
		}
		return String.format(Locale.ROOT, "Fluidos -> ramos da busca de declive: %d calculados, %d lembrados%n",
			searched - start[0], remembered - start[1]);
	}

	/** Memory of slope-search answers kept on one spread's {@code SpreadContext}. */
	public interface SlopeMemo {
		/** The remembered answer, or {@code Integer.MIN_VALUE}. */
		int butter$recall(BlockPos pos, int depth, Direction from);

		void butter$remember(BlockPos pos, int depth, Direction from, int distance);
	}
}
