package com.butter.opt.gui;

import com.butter.config.ButterConfigManager;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;

/**
 * Word wrapping ({@code Font.split}) measures every glyph again on each call, and some callers wrap the same text every
 * frame: {@code textWithWordWrap} (used by many mod screens and HUDs), the player list header and footer, chat hover
 * text. This keeps the lines of recent (font, text, width) triples, on the render thread only. Each caller gets its own
 * copy of the list. Cleared when fonts reload or their options change, and whenever it holds {@link #MAX_ENTRIES}.
 * Same lines as vanilla.
 */
public final class TextSplitCache {
	private static final int MAX_ENTRIES = 512;

	private record Key(Font font, FormattedText text, int width) {
	}

	private static final Map<Key, List<FormattedCharSequence>> LINES = new HashMap<>();
	private static volatile boolean stale;
	private static long hits;
	private static long misses;

	private TextSplitCache() {
	}

	public static List<FormattedCharSequence> split(Font font, FormattedText text, int width, Supplier<List<FormattedCharSequence>> original) {
		if (text == null || !RenderSystem.isOnRenderThread() || !ButterConfigManager.get().general.modEnabled
			|| !ButterConfigManager.get().quality.textSplitCache) {
			return original.get();
		}
		if (stale) {
			stale = false;
			LINES.clear();
		}
		Key key = new Key(font, text, width);
		List<FormattedCharSequence> lines = LINES.get(key);
		if (lines == null) {
			misses++;
			List<FormattedCharSequence> fresh = original.get();
			if (fresh == null) {
				return null;
			}
			if (LINES.size() >= MAX_ENTRIES) {
				LINES.clear();
			}
			LINES.put(key, new ArrayList<>(fresh));
			return fresh;
		}
		hits++;
		return new ArrayList<>(lines);
	}

	/** Fonts reloaded or their options changed: widths may differ. */
	public static void invalidate() {
		stale = true;
	}

	public static long hits() {
		return hits;
	}

	public static long misses() {
		return misses;
	}
}
