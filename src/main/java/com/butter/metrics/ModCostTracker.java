package com.butter.metrics;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.entity.BlockEntityType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Cost and savings per mod (registry namespace) for entities and block entities: time spent
 * ticking, extracting and submitting them, and how many Butter culled. Filled only during {@code /butter bench} or with
 * diagnostics on; subtract two {@link #snapshot()}s for a window.
 */
public final class ModCostTracker {
	public static final int ENTITY_TICK_NANOS = 0;
	public static final int ENTITY_EXTRACT_NANOS = 1;
	public static final int BE_EXTRACT_NANOS = 2;
	public static final int BE_SUBMIT_NANOS = 3;
	public static final int ENTITY_RENDER_CULLED = 4;
	public static final int ENTITY_TICK_SKIPPED = 5;
	public static final int BE_CULLED = 6;
	private static final int FIELDS = 7;

	private static final ModCostTracker INSTANCE = new ModCostTracker();

	private final Map<Object, long[]> byType = new IdentityHashMap<>();
	private final Map<Object, String> namespaceByType = new IdentityHashMap<>();

	private ModCostTracker() {
	}

	public static ModCostTracker getInstance() {
		return INSTANCE;
	}

	/** Adds {@code amount} to one counter of the mod owning {@code type} (EntityType or BlockEntityType). */
	public synchronized void add(Object type, int field, long amount) {
		if (type == null) {
			return;
		}
		long[] row = byType.get(type);
		if (row == null) {
			row = new long[FIELDS];
			byType.put(type, row);
			namespaceByType.put(type, namespaceOf(type));
		}
		row[field] += amount;
	}

	/** Adds one, if anything is going to read it: this runs for every culled entity of every frame. */
	public static void count(Object type, int field) {
		if (ButterMetrics.getInstance().isSubsystemTimingActive()) {
			INSTANCE.add(type, field, 1L);
		}
	}

	/** Per-mod totals so far. */
	public synchronized Snapshot snapshot() {
		Map<String, long[]> out = new HashMap<>();
		for (Map.Entry<Object, long[]> e : byType.entrySet()) {
			long[] dst = out.computeIfAbsent(namespaceByType.get(e.getKey()), k -> new long[FIELDS]);
			long[] src = e.getValue();
			for (int i = 0; i < FIELDS; i++) {
				dst[i] += src[i];
			}
		}
		return new Snapshot(out);
	}

	private static String namespaceOf(Object type) {
		try {
			Identifier id = null;
			if (type instanceof EntityType<?> et) {
				id = BuiltInRegistries.ENTITY_TYPE.getKey(et);
			} else if (type instanceof BlockEntityType<?> bet) {
				id = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(bet);
			}
			return id != null ? id.getNamespace() : "?";
		} catch (Throwable t) {
			return "?";
		}
	}

	public record ModRow(String namespace, long[] v) {
		public long get(int field) {
			return v[field];
		}

		public long totalNanos() {
			return v[ENTITY_TICK_NANOS] + v[ENTITY_EXTRACT_NANOS] + v[BE_EXTRACT_NANOS] + v[BE_SUBMIT_NANOS];
		}

		public long savedCount() {
			return v[ENTITY_RENDER_CULLED] + v[ENTITY_TICK_SKIPPED] + v[BE_CULLED];
		}
	}

	public record Snapshot(Map<String, long[]> byNamespace) {
		public Snapshot minus(Snapshot start) {
			Map<String, long[]> out = new HashMap<>();
			for (Map.Entry<String, long[]> e : byNamespace.entrySet()) {
				long[] base = start.byNamespace.get(e.getKey());
				long[] d = e.getValue().clone();
				if (base != null) {
					for (int i = 0; i < FIELDS; i++) {
						d[i] -= base[i];
					}
				}
				out.put(e.getKey(), d);
			}
			return new Snapshot(out);
		}

		/** Mods sorted by time spent, then by how much Butter saved; at most {@code limit}. */
		public List<ModRow> top(int limit) {
			List<ModRow> rows = new ArrayList<>();
			for (Map.Entry<String, long[]> e : byNamespace.entrySet()) {
				ModRow row = new ModRow(e.getKey(), e.getValue());
				if (row.totalNanos() > 0 || row.savedCount() > 0) {
					rows.add(row);
				}
			}
			rows.sort((a, b) -> {
				int c = Long.compare(b.totalNanos(), a.totalNanos());
				return c != 0 ? c : Long.compare(b.savedCount(), a.savedCount());
			});
			return rows.size() > limit ? rows.subList(0, limit) : rows;
		}

		/** Bench report section: one line per mod. */
		public String toText(int frames, int limit) {
			List<ModRow> rows = top(limit);
			if (rows.isEmpty()) {
				return "";
			}
			StringBuilder sb = new StringBuilder();
			sb.append(String.format(Locale.ROOT, "Cost per mod (ms in this run: entity ticks | entity extraction | block entity extraction | block entity submit ; Butter: block entities culled | entities culled | entity ticks skipped)%n"));
			for (ModRow r : rows) {
				sb.append(String.format(Locale.ROOT,
					"  %-28s %8.1f ms total (%.3f ms/frame) | %.1f | %.1f | %.1f | %.1f ; %d | %d | %d%n",
					r.namespace(), r.totalNanos() / 1e6, frames > 0 ? r.totalNanos() / 1e6 / frames : 0.0,
					r.get(ENTITY_TICK_NANOS) / 1e6, r.get(ENTITY_EXTRACT_NANOS) / 1e6,
					r.get(BE_EXTRACT_NANOS) / 1e6, r.get(BE_SUBMIT_NANOS) / 1e6,
					r.get(BE_CULLED), r.get(ENTITY_RENDER_CULLED), r.get(ENTITY_TICK_SKIPPED)));
			}
			return sb.toString();
		}
	}
}
