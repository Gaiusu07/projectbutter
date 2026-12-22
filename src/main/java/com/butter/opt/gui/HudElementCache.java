package com.butter.opt.gui;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.renderer.state.gui.GuiItemRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.gui.GuiTextRenderState;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Profiles every HUD element by id and, for mod elements that are expensive to extract, runs them
 * only at {@code hudHeavyElementRefreshHz}; in between it replays the render-state calls they made
 * last time (the same immutable element objects, so text stays laid out and items stay resolved).
 *
 * <p>Render thread only. Recording works by {@code GuiRenderStateRecordMixin} forwarding each
 * {@link GuiRenderState} call made while an element extracts.
 */
public final class HudElementCache {
	private static final HudElementCache INSTANCE = new HudElementCache();

	static final byte OP_ITEM = 0;
	static final byte OP_TEXT = 1;
	static final byte OP_ELEMENT = 2;
	static final byte OP_NEXT_STRATUM = 3;
	static final byte OP_UP = 4;

	private final Map<Identifier, Entry> entries = new HashMap<>();
	private Entry recording;
	private boolean replaying;
	private long layoutKey = Long.MIN_VALUE;
	/** The loading screen of a resource reload is up. */
	private boolean reloading;

	private long totalLiveNanos;
	private long totalLiveRuns;
	private long totalReplays;

	private HudElementCache() {
	}

	public static HudElementCache getInstance() {
		return INSTANCE;
	}

	public interface Extraction {
		void run();
	}

	/** Runs (or replays) one HUD element. */
	public void extract(Identifier id, GuiRenderState state, Extraction live) {
		if (id == null || state == null || recording != null || replaying) {
			live.run();
			return;
		}
		Entry entry = entries.computeIfAbsent(id, Entry::new);
		ButterConfig.QualitySettings cfg = ButterConfigManager.get().quality;
		checkLayout();
		boolean throttle = cfg.hudThrottleHeavyElements
			&& ButterConfigManager.get().general.modEnabled
			&& !reloading
			&& entry.cacheable
			&& !"minecraft".equals(id.getNamespace())
			&& !isExcluded(id.getNamespace(), cfg.hudThrottleExcludedMods)
			&& entry.avgNanos > cfg.hudHeavyElementThresholdMicros * 1000L;
		long now = System.nanoTime();

		if (throttle && !entry.announced) {
			entry.announced = true;
			ButterClientMod.LOGGER.info("[Butter] HUD element {} costs {} us per frame; now rebuilt at {} Hz (add its mod id to hudThrottleExcludedMods if it misbehaves).",
				id, entry.avgNanos / 1000, cfg.hudHeavyElementRefreshHz);
		}
		if (throttle && entry.valid && now - entry.lastLiveNanos < 1_000_000_000L / cfg.hudHeavyElementRefreshHz && !usesClosedTexture(entry)) {
			replay(entry, state);
			entry.replays++;
			totalReplays++;
			return;
		}

		entry.ops.clear();
		entry.args.clear();
		entry.valid = false;
		recording = entry;
		entry.sawUnsupported = false;
		long t0 = System.nanoTime();
		try {
			live.run();
		} finally {
			recording = null;
			long dt = System.nanoTime() - t0;
			entry.lastLiveNanos = now;
			// The first run loads classes and lays out its text for the first time: no measure of what it costs.
			entry.avgNanos = entry.liveRuns == 0 ? 0L : (entry.avgNanos * 7 + dt) / 8;
			entry.liveRuns++;
			entry.liveNanosTotal += dt;
			totalLiveNanos += dt;
			totalLiveRuns++;
			if (entry.sawUnsupported) {
				entry.cacheable = false; // picture-in-picture or blur: re-extract every frame
			}
			entry.valid = entry.cacheable;
		}
	}

	/** Whether the element gave up a texture its recording draws with, as a map does when it is resized. */
	private static boolean usesClosedTexture(Entry entry) {
		for (int i = 0, n = entry.ops.size(); i < n; i++) {
			if (entry.ops.getByte(i) == OP_ELEMENT) {
				TextureSetup textures = ((GuiElementRenderState) entry.args.get(i)).textureSetup();
				if (isClosed(textures.texure0()) || isClosed(textures.texure1()) || isClosed(textures.texure2())) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean isClosed(GpuTextureView texture) {
		return texture != null && texture.isClosed();
	}

	private void replay(Entry entry, GuiRenderState state) {
		replaying = true;
		try {
			List<Object> args = entry.args;
			for (int i = 0, n = entry.ops.size(); i < n; i++) {
				switch (entry.ops.get(i)) {
					case OP_ITEM -> state.addItem((GuiItemRenderState) args.get(i));
					case OP_TEXT -> state.addText((GuiTextRenderState) args.get(i));
					case OP_ELEMENT -> state.addGuiElement((GuiElementRenderState) args.get(i));
					case OP_NEXT_STRATUM -> state.nextStratum();
					case OP_UP -> state.up();
					default -> {
					}
				}
			}
		} catch (Throwable t) {
			entry.cacheable = false;
			entry.valid = false;
			ButterClientMod.LOGGER.warn("[Butter] HUD element {} can't be replayed; it will update every frame.", entry.id, t);
		} finally {
			replaying = false;
		}
	}

	private String excludedSource;
	private java.util.Set<String> excluded = java.util.Set.of();

	private boolean isExcluded(String namespace, String list) {
		if (list != excludedSource) {
			excludedSource = list;
			java.util.Set<String> set = new java.util.HashSet<>();
			for (String s : list.split("[,;\\s]+")) {
				if (!s.isBlank()) {
					set.add(s.trim().toLowerCase(java.util.Locale.ROOT));
				}
			}
			excluded = set;
		}
		return excluded.contains(namespace);
	}

	/**
	 * Any window size, GUI scale or screen change drops every recording. So does a resource reload, during which nothing
	 * is replayed either: the textures and fonts a recording points to are closed somewhere along the way.
	 */
	private void checkLayout() {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.getWindow() == null) {
			return;
		}
		long key = ((long) mc.getWindow().getGuiScaledWidth() << 32)
			^ ((long) mc.getWindow().getGuiScaledHeight() << 16)
			^ (long) mc.getWindow().getGuiScale()
			^ (mc.gui != null && mc.gui.screen() != null ? System.identityHashCode(mc.gui.screen()) * 31L : 0L);
		boolean loading = mc.gui != null && mc.gui.overlay() != null;
		if (key != layoutKey || loading != reloading) {
			layoutKey = key;
			reloading = loading;
			for (Entry e : entries.values()) {
				e.valid = false;
			}
		}
	}

	// --- called from GuiRenderStateRecordMixin -------------------------------------------------

	public boolean isRecording() {
		return recording != null;
	}

	void record(byte op, Object arg) {
		Entry e = recording;
		if (e != null) {
			e.ops.add(op);
			e.args.add(arg);
		}
	}

	public void recordItem(GuiItemRenderState s) {
		record(OP_ITEM, s);
	}

	public void recordText(GuiTextRenderState s) {
		record(OP_TEXT, s);
	}

	public void recordElement(GuiElementRenderState s) {
		record(OP_ELEMENT, s);
	}

	public void recordNextStratum() {
		record(OP_NEXT_STRATUM, null);
	}

	public void recordUp() {
		record(OP_UP, null);
	}

	public void recordUnsupported() {
		if (recording != null) {
			recording.sawUnsupported = true;
		}
	}

	// --- stats ----------------------------------------------------------------------------------

	public long getTotalReplays() {
		return totalReplays;
	}

	public long getTotalLiveRuns() {
		return totalLiveRuns;
	}

	public long getTotalLiveNanos() {
		return totalLiveNanos;
	}

	/** Snapshot of per-element totals, for benchmarks. */
	public List<ElementStats> snapshot() {
		List<ElementStats> out = new ArrayList<>(entries.size());
		for (Entry e : entries.values()) {
			out.add(new ElementStats(e.id, e.liveRuns, e.liveNanosTotal, e.replays, e.cacheable));
		}
		return out;
	}

	public record ElementStats(Identifier id, long liveRuns, long liveNanos, long replays, boolean cacheable) {
		public double avgLiveMillis() {
			return liveRuns == 0 ? 0.0 : liveNanos / 1_000_000.0 / liveRuns;
		}
	}

	public void reset() {
		entries.clear();
		recording = null;
		replaying = false;
	}

	private static final class Entry {
		final Identifier id;
		final it.unimi.dsi.fastutil.bytes.ByteArrayList ops = new it.unimi.dsi.fastutil.bytes.ByteArrayList();
		final List<Object> args = new ArrayList<>();
		boolean valid;
		boolean cacheable = true;
		boolean sawUnsupported;
		boolean announced;
		long avgNanos;
		long lastLiveNanos;
		long liveRuns;
		long liveNanosTotal;
		long replays;

		Entry(Identifier id) {
			this.id = id;
		}
	}
}
