package com.butter.metrics;

import com.butter.core.ButterClientMod;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.ref.WeakReference;
import net.minecraft.client.multiplayer.ClientLevel;

/**
 * A world left behind in memory after leaving it (a mod keeping a reference to the old level, its entities or chunks)
 * makes every new world join cost more memory and GC time. On leaving, the level is remembered weakly; on the next
 * world load, if at least a minute passed and a collection of the old generation ran since (young collections never
 * free a level), and the old level is still reachable, it is reported once per world.
 * Watching costs nothing while playing.
 */
public final class WorldLeakWatch {
	private static WeakReference<ClientLevel> left;
	private static long gcCountAtLeave;
	private static long leftAtNanos;
	private static final long MIN_WAIT_NANOS = 60_000_000_000L;
	private static int leaksSeen;

	private WorldLeakWatch() {
	}

	public static void leaving(ClientLevel level) {
		if (level != null && (left == null || left.get() != level)) {
			left = new WeakReference<>(level);
			gcCountAtLeave = gcCount();
			leftAtNanos = System.nanoTime();
		}
	}

	/** Next world loaded. */
	public static void check() {
		WeakReference<ClientLevel> ref = left;
		if (ref == null) {
			return;
		}
		// Screens shown while leaving (an exit panorama) may still draw the old world: not a leak while it is current.
		net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
		if (mc != null && mc.level != null && mc.level == ref.get()) {
			return;
		}
		if (System.nanoTime() - leftAtNanos < MIN_WAIT_NANOS || gcCount() <= gcCountAtLeave) {
			return;
		}
		left = null;
		ClientLevel old = ref.get();
		if (old != null) {
			leaksSeen++;
			ButterClientMod.LOGGER.warn("[Butter] The previous world ({}) is still in memory after leaving it ({} so far this session): "
				+ "some mod keeps a reference to it. Each world joined then costs more memory.", old.dimension().identifier(), leaksSeen);
		}
	}

	private static long gcCount() {
		long n = 0L;
		for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
			String name = gc.getName();
			// Only collections that reach old objects: G1 Old/Concurrent, Parallel/Serial old, ZGC and Shenandoah major cycles.
			if (name.contains("Minor") || !(name.contains("Old") || name.contains("Concurrent") || name.contains("Major") || name.contains("MarkSweep") || name.contains("Cycles"))) {
				continue;
			}
			long c = gc.getCollectionCount();
			if (c > 0L) {
				n += c;
			}
		}
		return n;
	}
}
