package com.butter.opt.pacing;

import com.butter.config.ButterConfigManager;
import com.butter.metrics.ButterMetrics;
import net.minecraft.client.Minecraft;
import net.minecraft.network.PacketProcessor;

import java.util.Locale;

/**
 * Spreads the client's packet handling over frames.
 *
 * <p>Since 26.x the client keeps received packets in {@link PacketProcessor} and handles every
 * one of them at the start of the next frame. Chunks come in batches sized for about 7 ms of
 * handling per game tick ({@code ChunkBatchSizeCalculator}), so the frame that receives a batch
 * does all of it at once while the frames around it do none. Here each frame handles packets for a
 * time budget, a quarter of the last frame time (2 to 8 ms, enough for at least 7 ms per tick at
 * any frame rate) and always at least one packet; the rest waits for the next frame, in order.
 * Everything is handled at once while no world is loaded, and whenever packets have been left over
 * for half a second, so the client never falls behind.
 *
 * <p>The batch calculator times a batch from its first packet to its last with the wall clock; if
 * the batch now spans frames that would read as slow chunk handling and the server would send
 * fewer chunks. So while pacing it is given a clock that only runs while packets are handled.
 */
public final class PacketPacing {
	private static final long MIN_BUDGET = 2_000_000L;
	private static final long MAX_BUDGET = 8_000_000L;
	private static final long MAX_BACKLOG_NANOS = 500_000_000L;

	private static boolean draining;
	private static boolean pacingThisDrain;
	private static long drainStart;
	private static long budget;
	private static long lastMark;
	private static long handledNanos;
	private static long backlogSince;
	private static int checks;

	private static long frames;
	private static long spreadFrames;
	private static long forcedDrains;
	private static long benchMaxNanos;
	private static long benchTotalNanos;

	private PacketPacing() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.pacing.spreadNetworkPackets;
	}

	/** Start of {@code processQueuedPackets}; only the client's processor is paced. */
	public static void beginDrain(PacketProcessor processor) {
		draining = false;
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || processor != mc.packetProcessor()) {
			return;
		}
		long now = System.nanoTime();
		draining = true;
		drainStart = now;
		lastMark = now;
		checks = 0;
		boolean enabled = isEnabled();
		boolean forced = mc.level == null || mc.player == null
			|| (backlogSince != 0L && now - backlogSince > MAX_BACKLOG_NANOS);
		if (enabled && forced && backlogSince != 0L) {
			forcedDrains++;
		}
		pacingThisDrain = enabled && !forced;
		long frame = mc.getFrameTimeNs();
		budget = Math.max(MIN_BUDGET, Math.min(MAX_BUDGET, frame / 4L));
	}

	/**
	 * The loop's emptiness check, between two packets; answers "empty" once the budget is spent so
	 * the rest waits for the next frame.
	 */
	public static boolean checkEmpty(boolean empty) {
		if (!draining) {
			return empty;
		}
		long now = System.nanoTime();
		if (checks++ > 0) {
			handledNanos += now - lastMark;
		}
		lastMark = now;
		if (empty) {
			return true;
		}
		return pacingThisDrain && checks > 1 && now - drainStart >= budget;
	}

	/** End of {@code processQueuedPackets}. */
	public static void endDrain(boolean leftover) {
		if (!draining) {
			return;
		}
		draining = false;
		long now = System.nanoTime();
		long spent = now - drainStart;
		frames++;
		if (leftover) {
			spreadFrames++;
			if (backlogSince == 0L) {
				backlogSince = now;
			}
		} else {
			backlogSince = 0L;
		}
		if (ButterMetrics.getInstance().isSubsystemTimingActive()) {
			benchTotalNanos += spent;
			if (spent > benchMaxNanos) {
				benchMaxNanos = spent;
			}
		}
	}

	/** Clock for the chunk batch calculator: real time unless pacing, then packet-handling time. */
	public static long batchClock(long wallNanos) {
		if (!isEnabled()) {
			return wallNanos;
		}
		return draining ? handledNanos + (System.nanoTime() - lastMark) : handledNanos;
	}

	public static long[] beginBench() {
		benchMaxNanos = 0L;
		benchTotalNanos = 0L;
		return new long[] {frames, spreadFrames, forcedDrains};
	}

	public static String statsText(long[] start, int benchFrames) {
		if (!isEnabled()) {
			return "Pacotes de rede -> espalhamento desligado" + System.lineSeparator();
		}
		long f = frames - start[0];
		long s = spreadFrames - start[1];
		long forced = forcedDrains - start[2];
		return String.format(Locale.ROOT,
			"Pacotes de rede -> pior frame %.2f ms, média %.3f ms/frame | %d frames deixaram pacotes para o seguinte, %d esvaziamentos forçados%n",
			benchMaxNanos / 1e6, benchFrames > 0 ? benchTotalNanos / 1e6 / benchFrames : 0.0, s, forced);
	}
}
