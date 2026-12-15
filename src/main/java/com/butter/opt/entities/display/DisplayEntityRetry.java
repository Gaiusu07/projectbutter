package com.butter.opt.entities.display;

import com.butter.config.ButterConfigManager;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;

import java.util.Locale;
import java.util.function.Supplier;

/**
 * Stops spawners from retrying a failing display entity every frame.
 *
 * <p>Spawners and trial spawners create the mob spinning in their cage the first time it is drawn
 * and keep it. If creating it fails (a mod throwing while the entity loads; vanilla catches the
 * exception, logs it with its whole stack trace and returns null), nothing is kept, so the next
 * frame tries again: one exception and one stack trace on the render thread per spawner per frame.
 * Here a failure is remembered per spawner together with the entity data it was for, and that same
 * data is not tried again for {@link #RETRY_NANOS}. The cage stays empty during that time, as it
 * already did; new spawn data is tried at once.
 */
public final class DisplayEntityRetry {
	private static final long RETRY_NANOS = 10_000_000_000L;

	private static long failures;
	private static long skipped;

	private CompoundTag failedTag;
	private long retryAt;

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.modpackEntities.throttleFailedDisplayEntities;
	}

	/** Runs {@code load} unless the same data failed less than {@link #RETRY_NANOS} ago. */
	public Entity load(CompoundTag tag, Supplier<Entity> load) {
		if (!isEnabled()) {
			return load.get();
		}
		long now = System.nanoTime();
		if (failedTag != null && now - retryAt < 0L && (failedTag == tag || failedTag.equals(tag))) {
			skipped++;
			return null;
		}
		Entity entity = load.get();
		if (entity == null) {
			failures++;
			failedTag = tag == null ? null : tag.copy();
			retryAt = now + RETRY_NANOS;
		} else {
			failedTag = null;
		}
		return entity;
	}

	public static long[] beginBench() {
		return new long[] {failures, skipped};
	}

	public static String statsText(long[] start) {
		if (!isEnabled()) {
			return "Entidades de spawner -> desligado" + System.lineSeparator();
		}
		return String.format(Locale.ROOT, "Entidades de spawner -> %d falhas ao criar, %d tentativas repetidas evitadas%n",
			failures - start[0], skipped - start[1]);
	}
}
