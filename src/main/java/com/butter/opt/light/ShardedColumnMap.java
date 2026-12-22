package com.butter.opt.light;

import it.unimi.dsi.fastutil.ints.IntCollection;
import it.unimi.dsi.fastutil.longs.Long2IntFunction;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIntBiConsumer;
import it.unimi.dsi.fastutil.longs.LongSet;

import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.IntBinaryOperator;
import java.util.function.LongFunction;
import java.util.function.LongToIntFunction;

/** {@link ShardedSectionMap} for the sky light engine's "highest section of each column" map. Same rules. */
public final class ShardedColumnMap extends Long2IntOpenHashMap {
	private final Long2IntOpenHashMap[] shards;
	private final boolean[] owned = new boolean[SectionShards.COUNT];

	public ShardedColumnMap() {
		this(new Long2IntOpenHashMap[SectionShards.COUNT]);
	}

	private ShardedColumnMap(Long2IntOpenHashMap[] shards) {
		super(0);
		this.shards = shards;
	}

	public static ShardedColumnMap of(Long2IntOpenHashMap source) {
		ShardedColumnMap map = new ShardedColumnMap();
		map.defaultReturnValue(source.defaultReturnValue());
		map.putAll(source);
		return map;
	}

	private Long2IntOpenHashMap writable(int index) {
		Long2IntOpenHashMap shard = shards[index];
		if (shard == null) {
			shard = new Long2IntOpenHashMap();
		} else if (owned[index]) {
			return shard;
		} else {
			shard = shard.clone();
		}
		shards[index] = shard;
		owned[index] = true;
		return shard;
	}

	@Override
	public ShardedColumnMap clone() {
		ShardedColumnMap copy = new ShardedColumnMap(shards.clone());
		copy.size = size;
		copy.defRetValue = defRetValue;
		Arrays.fill(owned, false);
		return copy;
	}

	@Override
	public int get(long key) {
		return getOrDefault(key, defRetValue);
	}

	@Override
	public int getOrDefault(long key, int fallback) {
		Long2IntOpenHashMap shard = shards[SectionShards.of(key)];
		return shard == null ? fallback : shard.getOrDefault(key, fallback);
	}

	@Override
	public boolean containsKey(long key) {
		Long2IntOpenHashMap shard = shards[SectionShards.of(key)];
		return shard != null && shard.containsKey(key);
	}

	@Override
	public int put(long key, int value) {
		Long2IntOpenHashMap shard = writable(SectionShards.of(key));
		int before = shard.size();
		int old = shard.put(key, value);
		if (shard.size() != before) {
			size++;
			return defRetValue;
		}
		return old;
	}

	@Override
	public int remove(long key) {
		if (!containsKey(key)) {
			return defRetValue;
		}
		int index = SectionShards.of(key);
		Long2IntOpenHashMap shard = writable(index);
		int old = shard.remove(key);
		size--;
		if (shard.isEmpty()) {
			shards[index] = null;
			owned[index] = false;
		}
		return old;
	}

	@Override
	public void clear() {
		Arrays.fill(shards, null);
		Arrays.fill(owned, false);
		size = 0;
	}

	// Everything below is not used by the light engine; it keeps the map correct for other callers.

	private Long2IntOpenHashMap flat() {
		Long2IntOpenHashMap flat = new Long2IntOpenHashMap(size);
		for (Long2IntOpenHashMap shard : shards) {
			if (shard != null) {
				flat.putAll(shard);
			}
		}
		return flat;
	}

	@Override
	public void ensureCapacity(int capacity) {
	}

	@Override
	public boolean trim() {
		return true;
	}

	@Override
	public boolean trim(int n) {
		return true;
	}

	@Override
	public void putAll(Map<? extends Long, ? extends Integer> source) {
		for (Map.Entry<? extends Long, ? extends Integer> entry : source.entrySet()) {
			put(entry.getKey().longValue(), entry.getValue().intValue());
		}
	}

	@Override
	public int addTo(long key, int increment) {
		int old = get(key);
		put(key, old + increment);
		return old;
	}

	@Override
	public int putIfAbsent(long key, int value) {
		if (containsKey(key)) {
			return get(key);
		}
		put(key, value);
		return defRetValue;
	}

	@Override
	public boolean remove(long key, int value) {
		if (!containsKey(key) || get(key) != value) {
			return false;
		}
		remove(key);
		return true;
	}

	@Override
	public boolean replace(long key, int oldValue, int value) {
		if (!containsKey(key) || get(key) != oldValue) {
			return false;
		}
		put(key, value);
		return true;
	}

	@Override
	public int replace(long key, int value) {
		return containsKey(key) ? put(key, value) : defRetValue;
	}

	@Override
	public int computeIfAbsent(long key, LongToIntFunction function) {
		if (containsKey(key)) {
			return get(key);
		}
		int value = function.applyAsInt(key);
		put(key, value);
		return value;
	}

	@Override
	public int computeIfAbsent(long key, Long2IntFunction function) {
		if (containsKey(key)) {
			return get(key);
		}
		if (!function.containsKey(key)) {
			return defRetValue;
		}
		int value = function.get(key);
		put(key, value);
		return value;
	}

	@Override
	public int computeIfAbsentNullable(long key, LongFunction<? extends Integer> function) {
		if (containsKey(key)) {
			return get(key);
		}
		return store(key, function.apply(key));
	}

	@Override
	public int computeIfPresent(long key, BiFunction<? super Long, ? super Integer, ? extends Integer> function) {
		return containsKey(key) ? store(key, function.apply(key, get(key))) : defRetValue;
	}

	@Override
	public int compute(long key, BiFunction<? super Long, ? super Integer, ? extends Integer> function) {
		return store(key, function.apply(key, containsKey(key) ? get(key) : null));
	}

	@Override
	public int mergeInt(long key, int value, IntBinaryOperator function) {
		int merged = containsKey(key) ? function.applyAsInt(get(key), value) : value;
		put(key, merged);
		return merged;
	}

	@Override
	public int merge(long key, int value, BiFunction<? super Integer, ? super Integer, ? extends Integer> function) {
		return containsKey(key) ? store(key, function.apply(get(key), value)) : store(key, value);
	}

	private int store(long key, Integer value) {
		if (value == null) {
			remove(key);
			return defRetValue;
		}
		put(key, value.intValue());
		return Objects.requireNonNull(value);
	}

	@Override
	public boolean containsValue(int value) {
		return flat().containsValue(value);
	}

	@Override
	public void forEach(LongIntBiConsumer consumer) {
		flat().forEach(consumer);
	}

	@Override
	public Long2IntMap.FastEntrySet long2IntEntrySet() {
		return flat().long2IntEntrySet();
	}

	@Override
	public LongSet keySet() {
		return flat().keySet();
	}

	@Override
	public IntCollection values() {
		return flat().values();
	}

	@Override
	public int hashCode() {
		return flat().hashCode();
	}
}
