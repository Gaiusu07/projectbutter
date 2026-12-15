package com.butter.opt.gui;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

/**
 * Screens build the hovered item's tooltip every frame ({@code Screen.getTooltipFromItem}), and in a modpack many mods
 * add lines to it (mod names, food values, enchantment descriptions, recipe hints). The lines of the stack last shown
 * are kept for {@link #KEEP_NANOS} (one game tick) and reused while the same stack, player and advanced-tooltip
 * setting are asked for; each caller gets its own copy. What changes from vanilla: a change to the stack, or a
 * modifier key that a mod reads, shows up to one tick (50 ms) later.
 */
public final class TooltipCache {
	private static final long KEEP_NANOS = 50_000_000L;

	private static ItemStack lastStack;
	private static Object lastPlayer;
	private static boolean lastAdvanced;
	private static long lastNanos;
	private static List<Component> lastLines;
	private static long hits;
	private static long misses;

	private TooltipCache() {
	}

	public static List<Component> get(Minecraft mc, ItemStack stack, Supplier<List<Component>> original) {
		ButterConfig config = ButterConfigManager.get();
		if (stack == null || mc == null || !config.general.modEnabled || !config.quality.tooltipCache || !RenderSystem.isOnRenderThread()) {
			return original.get();
		}
		long now = System.nanoTime();
		boolean advanced = mc.options != null && mc.options.advancedItemTooltips;
		if (stack == lastStack && mc.player == lastPlayer && advanced == lastAdvanced && lastLines != null
			&& now - lastNanos < KEEP_NANOS) {
			hits++;
			return new ArrayList<>(lastLines);
		}
		misses++;
		List<Component> lines = original.get();
		if (lines != null) {
			lastStack = stack;
			lastPlayer = mc.player;
			lastAdvanced = advanced;
			lastNanos = now;
			lastLines = new ArrayList<>(lines);
		}
		return lines;
	}

	/** World exit: drop references to the old world's stacks and player. */
	public static void clear() {
		lastStack = null;
		lastPlayer = null;
		lastLines = null;
	}

	public static long hits() {
		return hits;
	}

	public static long misses() {
		return misses;
	}
}
