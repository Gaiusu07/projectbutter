package com.butter.opt.sound;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.mixin.sound.LibraryChannelsAccessor;
import com.mojang.blaze3d.audio.Library;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Vanilla gives every sound a channel, waiting on the sound thread for it, even when it starts too far away to be
 * heard, and in a busy modpack the pool of channels fills up and later sounds fail. Two kinds of sound are dropped
 * before they take a channel:
 * <ul>
 * <li>A short positional sound that starts farther than its hearing distance plus {@link #RANGE_MARGIN} blocks:
 * linear attenuation makes it silent there. It would only be heard if the listener got within range while it still
 * plays.</li>
 * <li>While the channel pool is at least three-quarters full, a short sound identical to one already started this
 * tick in the same 2-block cell: the copy would only make it louder, and it takes a channel another sound needs.</li>
 * </ul>
 * Looping, tickable (moving), relative and non-attenuated sounds are never dropped.
 */
public final class SoundPlayGuard {
	private static final double RANGE_MARGIN = 8.0;

	private static final LongOpenHashSet STARTED_THIS_TICK = new LongOpenHashSet();
	private static int lastTick = Integer.MIN_VALUE;
	private static long outOfRange;
	private static long duplicates;
	private static boolean failed;

	private SoundPlayGuard() {
	}

	/** Render thread (sound engine play). */
	public static boolean shouldDrop(SoundInstance instance, Sound sound, float attenuationDistance, Vec3 position,
			boolean looping, Vec3 listener, LibraryChannelsAccessor library, int tick) {
		if (failed || looping || instance instanceof TickableSoundInstance || instance.isRelative()
				|| instance.getAttenuation() != SoundInstance.Attenuation.LINEAR || sound.shouldStream()) {
			return false;
		}
		try {
			ButterConfig config = ButterConfigManager.get();
			if (!config.general.modEnabled || !config.pacing.soundChannelGuard) {
				return false;
			}
			double reach = attenuationDistance + RANGE_MARGIN;
			if (listener != null && position.distanceToSqr(listener) > reach * reach) {
				outOfRange++;
				return true;
			}
			Library.ChannelPool pool = library.butter$getStaticChannels();
			int max = pool.getMaxCount();
			if (max <= 0 || pool.getUsedCount() * 4 < max * 3) {
				return false;
			}
			if (tick != lastTick) {
				STARTED_THIS_TICK.clear();
				lastTick = tick;
			}
			long key = sound.getLocation().hashCode() * 0x9E3779B97F4A7C15L
				+ (Mth.floor(position.x / 2.0) * 31L + Mth.floor(position.y / 2.0)) * 1_000_003L
				+ Mth.floor(position.z / 2.0);
			if (!STARTED_THIS_TICK.add(key)) {
				duplicates++;
				return true;
			}
			return false;
		} catch (Throwable t) {
			failed = true;
			ButterClientMod.LOGGER.warn("[Butter] Sound channel guard disabled after an error.", t);
			return false;
		}
	}

	/** Logs and clears the counts (world exit). */
	public static void logAndReset() {
		if (outOfRange > 0L || duplicates > 0L) {
			ButterClientMod.LOGGER.info("[Butter] Sounds dropped this world: {} out of hearing range, {} duplicates while channels were busy",
				outOfRange, duplicates);
		}
		outOfRange = 0L;
		duplicates = 0L;
	}
}
