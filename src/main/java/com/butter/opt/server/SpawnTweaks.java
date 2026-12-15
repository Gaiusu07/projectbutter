package com.butter.opt.server;

import com.butter.config.ButterConfigManager;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.util.Arrays;
import java.util.Locale;

/**
 * Faster natural spawning, with vanilla's results.
 *
 * <p>Each spawn attempt asks the same questions several times about the same block: which mobs can
 * spawn here (structures first, then the biome's list) is worked out once to pick the mob and again
 * to check it, and the biome's spawn settings are read once more to weigh the spawn's cost. While
 * vanilla counts the mobs every tick, it also reads the biome's spawn settings at each mob's block,
 * even when many mobs stand on the same block (pens, farms). Nothing these answers depend on changes
 * in between, so Butter keeps them for the rest of that pass, and forgets them as soon as a mob joins
 * the world.
 */
public final class SpawnTweaks {
	private static final int SLOTS = 16;
	private static final ThreadLocal<SpawnTweaks> STATE = ThreadLocal.withInitial(SpawnTweaks::new);

	private static long listsWorked;
	private static long listsReused;
	private static long biomeRead;
	private static long biomeReused;

	// One spawn pass: one level, one category.
	private boolean active;
	private Object level;
	private Object category;
	private Object attributes;
	private final long[] listKeys = new long[SLOTS];
	private final Object[] lists = new Object[SLOTS];
	private int listCount;
	private final long[] settingKeys = new long[SLOTS];
	private final Object[] settings = new Object[SLOTS];
	private int settingCount;

	// One mob count.
	private Object censusAttributes;
	private final Long2ObjectOpenHashMap<Object> census = new Long2ObjectOpenHashMap<>();

	private SpawnTweaks() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.server.fastMobSpawning && !ServerTweaks.LITHIUM;
	}

	public static SpawnTweaks state() {
		return STATE.get();
	}

	public void beginPass(Object level, Object category, Object attributes) {
		forgetPass();
		if (isEnabled()) {
			this.active = true;
			this.level = level;
			this.category = category;
			this.attributes = attributes;
		}
	}

	public void endPass() {
		forgetPass();
		this.active = false;
		this.level = null;
		this.category = null;
		this.attributes = null;
	}

	/** A mob joined the world: answers from before may no longer hold. */
	public void mobAdded() {
		forgetPass();
	}

	private void forgetPass() {
		Arrays.fill(this.lists, 0, this.listCount, null);
		Arrays.fill(this.settings, 0, this.settingCount, null);
		this.listCount = 0;
		this.settingCount = 0;
	}

	/** The spawn list worked out earlier in this pass for this block, or {@code null}. */
	public Object recallList(Object level, Object category, long pos) {
		if (!this.active || level != this.level || category != this.category) {
			return null;
		}
		for (int i = 0; i < this.listCount; i++) {
			if (this.listKeys[i] == pos) {
				listsReused++;
				return this.lists[i];
			}
		}
		return null;
	}

	public void rememberList(Object level, Object category, long pos, Object list) {
		listsWorked++;
		if (!this.active || level != this.level || category != this.category || list == null || this.listCount == SLOTS) {
			return;
		}
		this.listKeys[this.listCount] = pos;
		this.lists[this.listCount++] = list;
	}

	/** The biome's spawn settings read earlier in this pass at this block, or {@code null}. */
	public Object recallSettings(Object attributes, long pos) {
		if (this.active && attributes == this.attributes) {
			for (int i = 0; i < this.settingCount; i++) {
				if (this.settingKeys[i] == pos) {
					biomeReused++;
					return this.settings[i];
				}
			}
		} else if (attributes == this.censusAttributes) {
			Object known = this.census.get(pos);
			if (known != null) {
				biomeReused++;
			}
			return known;
		}
		return null;
	}

	public void rememberSettings(Object attributes, long pos, Object value) {
		biomeRead++;
		if (value == null) {
			return;
		}
		if (this.active && attributes == this.attributes) {
			if (this.settingCount < SLOTS) {
				this.settingKeys[this.settingCount] = pos;
				this.settings[this.settingCount++] = value;
			}
		} else if (attributes == this.censusAttributes) {
			this.census.put(pos, value);
		}
	}

	public void beginCensus(Object attributes) {
		this.census.clear();
		this.censusAttributes = isEnabled() ? attributes : null;
	}

	public void endCensus() {
		this.censusAttributes = null;
		if (this.census.size() > 4096) {
			this.census.trim(64);
		}
		this.census.clear();
	}

	/** Reads the biome's spawn settings at a block, once per pass or count. */
	public static Object settingsAt(net.minecraft.world.attribute.EnvironmentAttributeSystem attributes,
		net.minecraft.world.attribute.EnvironmentAttribute<?> attribute, net.minecraft.core.BlockPos pos,
		com.llamalad7.mixinextras.injector.wrapoperation.Operation<Object> original) {
		if (attribute != net.minecraft.world.attribute.EnvironmentAttributes.NATURAL_MOB_SPAWNS) {
			return original.call(attributes, attribute, pos);
		}
		SpawnTweaks state = STATE.get();
		long key = pos.asLong();
		Object known = state.recallSettings(attributes, key);
		if (known != null) {
			return known;
		}
		Object value = original.call(attributes, attribute, pos);
		state.rememberSettings(attributes, key, value);
		return value;
	}

	public static long[] beginBench() {
		return new long[]{listsWorked, listsReused, biomeRead, biomeReused};
	}

	public static String statsText(long[] start) {
		if (ServerTweaks.LITHIUM) {
			return "Spawn de mobs -> desligado (Lithium)" + System.lineSeparator();
		}
		if (!isEnabled()) {
			return "Spawn de mobs -> desligado" + System.lineSeparator();
		}
		return String.format(Locale.ROOT, "Spawn de mobs -> listas de spawn: %d calculadas, %d reaproveitadas; bioma: %d lido, %d reaproveitado%n",
			listsWorked - start[0], listsReused - start[1], biomeRead - start[2], biomeReused - start[3]);
	}
}
