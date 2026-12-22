package com.butter.opt.visibility;

import com.butter.core.ButterClientMod;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** A copy of another set that can be taken again and again into the same arrays. */
public final class ReusableLongSet extends LongOpenHashSet {
	private static final VarHandle KEY;
	private static final VarHandle MASK;
	private static final VarHandle CONTAINS_NULL;
	private static final VarHandle N;
	private static final VarHandle MAX_FILL;

	static {
		VarHandle key = null;
		VarHandle mask = null;
		VarHandle containsNull = null;
		VarHandle n = null;
		VarHandle maxFill = null;
		try {
			MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(LongOpenHashSet.class, MethodHandles.lookup());
			mask = lookup.findVarHandle(LongOpenHashSet.class, "mask", int.class);
			containsNull = lookup.findVarHandle(LongOpenHashSet.class, "containsNull", boolean.class);
			n = lookup.findVarHandle(LongOpenHashSet.class, "n", int.class);
			maxFill = lookup.findVarHandle(LongOpenHashSet.class, "maxFill", int.class);
			key = lookup.findVarHandle(LongOpenHashSet.class, "key", long[].class);
		} catch (ReflectiveOperationException | RuntimeException e) {
			ButterClientMod.LOGGER.debug("[Butter] Sets are copied anew each time.", e);
		}
		KEY = key;
		MASK = mask;
		CONTAINS_NULL = containsNull;
		N = n;
		MAX_FILL = maxFill;
	}

	/** Whether {@link #copyFrom} can be used at all. */
	public static boolean isSupported() {
		return KEY != null;
	}

	/** Makes this set equal to {@code source}, keeping the array when the size is the same. */
	public ReusableLongSet copyFrom(LongOpenHashSet source) {
		long[] from = (long[]) KEY.get(source);
		if (key.length == from.length) {
			System.arraycopy(from, 0, key, 0, from.length);
		} else {
			key = from.clone();
		}
		mask = (int) MASK.get(source);
		containsNull = (boolean) CONTAINS_NULL.get(source);
		n = (int) N.get(source);
		maxFill = (int) MAX_FILL.get(source);
		size = source.size();
		return this;
	}
}
