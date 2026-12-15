package com.butter.metrics;

import com.butter.core.ButterClientMod;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Times the per-entity and per-block-entity render-state extraction by type, and logs any single
 * extraction slow enough to cause a visible hitch, with what and where it was. Render thread only.
 */
public final class EntityExtractProfiler {
	private static final EntityExtractProfiler INSTANCE = new EntityExtractProfiler("extraction");
	/** Same bookkeeping for client entity ticks. */
	public static final EntityExtractProfiler TICKS = new EntityExtractProfiler("tick");

	private final String activity;
	/** A single extraction at least this long is logged (it alone costs a frame at 60 FPS). */
	private static final long SLOW_NANOS = 4_000_000L;
	private static final long LOG_INTERVAL_NANOS = 2_000_000_000L;

	private final Map<Object, Stats> byType = new IdentityHashMap<>();
	private long slowEvents;
	private long lastLogNanos;
	private int suppressedLogs;

	private EntityExtractProfiler(String activity) {
		this.activity = activity;
	}

	public static EntityExtractProfiler getInstance() {
		return INSTANCE;
	}

	/**
	 * @param type     the EntityType or BlockEntityType (identity key)
	 * @param subject  the Entity or BlockEntity, read only to describe a slow event
	 */
	public void record(Object type, boolean blockEntity, long nanos, Object subject) {
		ModCostTracker.getInstance().add(type, this == TICKS ? ModCostTracker.ENTITY_TICK_NANOS
			: blockEntity ? ModCostTracker.BE_EXTRACT_NANOS : ModCostTracker.ENTITY_EXTRACT_NANOS, nanos);
		Stats s = byType.get(type);
		if (s == null) {
			s = new Stats(labelOf(type), blockEntity);
			byType.put(type, s);
		}
		s.count++;
		s.totalNanos += nanos;
		if (nanos > s.windowMaxNanos) {
			s.windowMaxNanos = nanos;
		}
		if (nanos > s.maxNanos) {
			s.maxNanos = nanos;
		}
		if (nanos >= SLOW_NANOS) {
			s.slowCount++;
			slowEvents++;
			long now = System.nanoTime();
			if (now - lastLogNanos >= LOG_INTERVAL_NANOS) {
				ButterClientMod.LOGGER.info("[Butter] Slow {} {}: {} took {} ms at {}{}",
					blockEntity ? "block entity" : "entity", activity, s.label, String.format(java.util.Locale.ROOT, "%.2f", nanos / 1e6),
					whereOf(subject), suppressedLogs > 0 ? " (+" + suppressedLogs + " more since last report)" : "");
				lastLogNanos = now;
				suppressedLogs = 0;
			} else {
				suppressedLogs++;
			}
		}
	}

	private static String labelOf(Object type) {
		try {
			if (type instanceof net.minecraft.world.entity.EntityType<?> et) {
				return String.valueOf(net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(et));
			}
			if (type instanceof net.minecraft.world.level.block.entity.BlockEntityType<?> bet) {
				return String.valueOf(net.minecraft.core.registries.BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(bet));
			}
		} catch (Throwable ignored) {
		}
		return String.valueOf(type);
	}

	private static String whereOf(Object subject) {
		try {
			if (subject instanceof net.minecraft.world.entity.Entity e) {
				return e.blockPosition().toShortString() + " (id " + e.getId() + ")";
			}
			if (subject instanceof net.minecraft.world.level.block.entity.BlockEntity be) {
				return be.getBlockPos().toShortString();
			}
		} catch (Throwable ignored) {
		}
		return "?";
	}

	/** Starts a new window for {@link TypeStats#windowMaxNanos()}, e.g. at the start of a benchmark. */
	public void resetWindowMax() {
		for (Stats s : byType.values()) {
			s.windowMaxNanos = 0;
		}
	}

	public long getSlowEvents() {
		return slowEvents;
	}

	/** Logs the types that cost the most in total since the last call, then starts over (world exit). */
	public void logTopAndReset(int limit) {
		if (byType.isEmpty()) {
			return;
		}
		List<Stats> all = new ArrayList<>(byType.values());
		all.sort((a, b) -> Long.compare(b.totalNanos, a.totalNanos));
		long total = 0L;
		for (Stats s : all) {
			total += s.totalNanos;
		}
		StringBuilder sb = new StringBuilder(512);
		for (int i = 0; i < Math.min(limit, all.size()); i++) {
			Stats s = all.get(i);
			sb.append(String.format(java.util.Locale.ROOT, "\n[Butter]   %s: %.0f ms total, %d x, %.0f us avg, max %.1f ms",
				s.label, s.totalNanos / 1.0e6, s.count, s.count > 0 ? s.totalNanos / 1.0e3 / s.count : 0.0, s.maxNanos / 1.0e6));
		}
		ButterClientMod.LOGGER.info("[Butter] Client entity {} cost this world: {} ms over {} types; top {}:{}",
			activity, String.format(java.util.Locale.ROOT, "%.0f", total / 1.0e6), all.size(), Math.min(limit, all.size()), sb);
		byType.clear();
	}

	public List<TypeStats> snapshot() {
		List<TypeStats> out = new ArrayList<>(byType.size());
		for (Stats s : byType.values()) {
			out.add(new TypeStats(s.label, s.blockEntity, s.count, s.totalNanos, s.maxNanos, s.windowMaxNanos, s.slowCount));
		}
		return out;
	}

	public record TypeStats(String label, boolean blockEntity, long count, long totalNanos, long maxNanos, long windowMaxNanos, long slowCount) {
	}

	private static final class Stats {
		final String label;
		final boolean blockEntity;
		long count;
		long totalNanos;
		long maxNanos;
		long windowMaxNanos;
		long slowCount;

		Stats(String label, boolean blockEntity) {
			this.label = label;
			this.blockEntity = blockEntity;
		}
	}
}
