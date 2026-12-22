package com.butter.opt.light;

import it.unimi.dsi.fastutil.longs.Long2ObjectFunction;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongObjectBiConsumer;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.ObjectCollection;

import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.LongFunction;

/**
 * A section map whose {@link #clone()} shares its contents instead of copying them.
 *
 * <p>The light engine publishes its results by cloning the map of every loaded section after each batch of
 * light updates; at long render distances that is megabytes per copy, and most of what the garbage collector
 * has to clean while chunks load. Here the entries live in shards ({@link SectionShards}). A clone copies only
 * the list of shards, and a shard is copied the first time either map writes to it afterwards.
 *
 * <p>Threading is the same as the vanilla map: one thread writes, clones and publishes; the published clone is
 * only read. A shard reachable from a clone is never written again, so its readers see it frozen.
 *
 * <p>{@code keySet}, {@code values} and {@code long2ObjectEntrySet} return views of a plain copy: the light
 * engine never uses them, they are here for other mods. Removing through them does not change this map.
 */
public final class ShardedSectionMap<V> extends Long2ObjectOpenHashMap<V> {
	private final Long2ObjectOpenHashMap<V>[] shards;
	/** Shards only this map can reach, and so may write to. */
	private final boolean[] owned = new boolean[SectionShards.COUNT];

	@SuppressWarnings("unchecked")
	public ShardedSectionMap() {
		this(new Long2ObjectOpenHashMap[SectionShards.COUNT]);
	}

	private ShardedSectionMap(Long2ObjectOpenHashMap<V>[] shards) {
		super(0);
		this.shards = shards;
	}

	public static <V> ShardedSectionMap<V> of(Long2ObjectOpenHashMap<V> source) {
		ShardedSectionMap<V> map = new ShardedSectionMap<>();
		map.defaultReturnValue(source.defaultReturnValue());
		map.putAll(source);
		return map;
	}

	private Long2ObjectOpenHashMap<V> writable(int index) {
		Long2ObjectOpenHashMap<V> shard = shards[index];
		if (shard == null) {
			shard = new Long2ObjectOpenHashMap<>();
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
	public ShardedSectionMap<V> clone() {
		ShardedSectionMap<V> copy = new ShardedSectionMap<>(shards.clone());
		copy.size = size;
		copy.defRetValue = defRetValue;
		Arrays.fill(owned, false);
		return copy;
	}

	@Override
	public V get(long key) {
		return getOrDefault(key, defRetValue);
	}

	@Override
	public V getOrDefault(long key, V fallback) {
		Long2ObjectOpenHashMap<V> shard = shards[SectionShards.of(key)];
		return shard == null ? fallback : shard.getOrDefault(key, fallback);
	}

	@Override
	public boolean containsKey(long key) {
		Long2ObjectOpenHashMap<V> shard = shards[SectionShards.of(key)];
		return shard != null && shard.containsKey(key);
	}

	@Override
	public V put(long key, V value) {
		Long2ObjectOpenHashMap<V> shard = writable(SectionShards.of(key));
		int before = shard.size();
		V old = shard.put(key, value);
		if (shard.size() != before) {
			size++;
			return defRetValue;
		}
		return old;
	}

	@Override
	public V remove(long key) {
		if (!containsKey(key)) {
			return defRetValue;
		}
		int index = SectionShards.of(key);
		Long2ObjectOpenHashMap<V> shard = writable(index);
		V old = shard.remove(key);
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

	/** A plain map with the same entries. */
	private Long2ObjectOpenHashMap<V> flat() {
		Long2ObjectOpenHashMap<V> flat = new Long2ObjectOpenHashMap<>(size);
		for (Long2ObjectOpenHashMap<V> shard : shards) {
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
	public void putAll(Map<? extends Long, ? extends V> source) {
		for (Map.Entry<? extends Long, ? extends V> entry : source.entrySet()) {
			put(entry.getKey().longValue(), entry.getValue());
		}
	}

	@Override
	public V putIfAbsent(long key, V value) {
		if (containsKey(key)) {
			return get(key);
		}
		put(key, value);
		return defRetValue;
	}

	@Override
	public boolean remove(long key, Object value) {
		if (!containsKey(key) || !Objects.equals(get(key), value)) {
			return false;
		}
		remove(key);
		return true;
	}

	@Override
	public boolean replace(long key, V oldValue, V value) {
		if (!containsKey(key) || !Objects.equals(get(key), oldValue)) {
			return false;
		}
		put(key, value);
		return true;
	}

	@Override
	public V replace(long key, V value) {
		return containsKey(key) ? put(key, value) : defRetValue;
	}

	@Override
	public V computeIfAbsent(long key, LongFunction<? extends V> function) {
		if (containsKey(key)) {
			return get(key);
		}
		V value = function.apply(key);
		put(key, value);
		return value;
	}

	@Override
	public V computeIfAbsent(long key, Long2ObjectFunction<? extends V> function) {
		if (containsKey(key)) {
			return get(key);
		}
		if (!function.containsKey(key)) {
			return defRetValue;
		}
		V value = function.get(key);
		put(key, value);
		return value;
	}

	@Override
	public V computeIfPresent(long key, BiFunction<? super Long, ? super V, ? extends V> function) {
		V old = containsKey(key) ? get(key) : null;
		return old == null ? defRetValue : store(key, function.apply(key, old));
	}

	@Override
	public V compute(long key, BiFunction<? super Long, ? super V, ? extends V> function) {
		return store(key, function.apply(key, containsKey(key) ? get(key) : null));
	}

	@Override
	public V merge(long key, V value, BiFunction<? super V, ? super V, ? extends V> function) {
		Objects.requireNonNull(value);
		V old = containsKey(key) ? get(key) : null;
		return store(key, old == null ? value : function.apply(old, value));
	}

	private V store(long key, V value) {
		if (value == null) {
			remove(key);
			return defRetValue;
		}
		put(key, value);
		return value;
	}

	@Override
	public boolean containsValue(Object value) {
		return flat().containsValue(value);
	}

	@Override
	public void forEach(LongObjectBiConsumer<? super V> consumer) {
		flat().forEach(consumer);
	}

	@Override
	public Long2ObjectMap.FastEntrySet<V> long2ObjectEntrySet() {
		return flat().long2ObjectEntrySet();
	}

	@Override
	public LongSet keySet() {
		return flat().keySet();
	}

	@Override
	public ObjectCollection<V> values() {
		return flat().values();
	}

	@Override
	public int hashCode() {
		return flat().hashCode();
	}
}
