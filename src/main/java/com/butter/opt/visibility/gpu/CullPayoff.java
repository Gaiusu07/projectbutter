package com.butter.opt.visibility.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.commands.RenderPass;

import java.util.Arrays;
import java.util.OptionalLong;

/**
 * Decides whether culling on the GPU is worth it here, by timing it. What it saves depends on the vertices hidden
 * and on how the card handles them; what it costs, on reading a depth buffer the size of the screen. A card weak
 * on geometry gains at once, a strong one at 8K loses, and flying high changes the answer, so nothing is assumed:
 * every few seconds a handful of frames alternate with and without it and the faster way is kept.
 */
final class CullPayoff {
	private static final long INTERVAL_NANOS = 4_000_000_000L;
	private static final int SEGMENT_FRAMES = 6;
	/** First frames of a segment, still paying for the switch. */
	private static final int SETTLE_FRAMES = 2;
	private static final int SEGMENTS = 6;
	private static final int RING = 8;
	/** Turning it on takes a clear gain; keeping it on only takes not losing. */
	private static final double TURN_ON_BELOW = 0.95;
	private static final double KEEP_BELOW = 1.0;

	private GpuQueryPool pool;
	/** What each ring slot timed: 0 nothing, 1 a frame without culling, 2 one with it. */
	private final byte[] kind = new byte[RING];
	private int slot;
	private boolean started;

	private boolean culling;
	private boolean probing;
	private int probeFrame;
	private long lastProbe;
	private byte sampleKind;
	private final long[][] nanos = new long[3][SEGMENTS * SEGMENT_FRAMES];
	private final int[] samples = new int[3];
	private double lastWith;
	private double lastWithout;

	/** Once per frame, before anything is drawn: whether to cull in this one. */
	boolean nextFrame() {
		sampleKind = 0;
		if (!probing) {
			if (lastProbe != 0L && System.nanoTime() - lastProbe < INTERVAL_NANOS) {
				return culling;
			}
			probing = true;
			probeFrame = 0;
			Arrays.fill(samples, 0);
			Arrays.fill(kind, (byte) 0);
		}
		int segment = probeFrame / SEGMENT_FRAMES;
		if (segment >= SEGMENTS) {
			// The last timings are still on their way.
			if (probeFrame++ >= SEGMENTS * SEGMENT_FRAMES + RING) {
				decide();
			}
			return culling;
		}
		boolean cull = (segment & 1) == 0 ? culling : !culling;
		if (probeFrame++ % SEGMENT_FRAMES >= SETTLE_FRAMES) {
			sampleKind = (byte) (cull ? 2 : 1);
		}
		return cull;
	}

	private void decide() {
		probing = false;
		lastProbe = System.nanoTime();
		if (samples[1] == 0 || samples[2] == 0) {
			return;
		}
		lastWithout = typical(1);
		lastWith = typical(2);
		culling = lastWith < lastWithout * (culling ? KEEP_BELOW : TURN_ON_BELOW);
	}

	/**
	 * The second smallest of a dozen. In many frames something else (the desktop, chunk uploads) takes the card in
	 * the middle and adds a fixed amount; averages and medians land on either side by chance, this one does not.
	 */
	private long typical(int of) {
		Arrays.sort(nanos[of], 0, samples[of]);
		return nanos[of][samples[of] / 8];
	}

	/** The main pass is about to draw opaque terrain. */
	void begin(RenderPass pass) {
		started = false;
		if (!probing || pass == null) {
			return;
		}
		if (pool == null) {
			pool = RenderSystem.getDevice().createTimestampQueryPool(RING * 2);
		}
		slot = (slot + 1) % RING;
		if (kind[slot] != 0) {
			OptionalLong from = pool.getValue(slot * 2);
			OptionalLong to = pool.getValue(slot * 2 + 1);
			if (from.isPresent() && to.isPresent() && to.getAsLong() > from.getAsLong()) {
				nanos[kind[slot]][samples[kind[slot]]++] = to.getAsLong() - from.getAsLong();
			}
			kind[slot] = 0;
		}
		if (sampleKind != 0) {
			pass.writeTimestamp(pool, slot * 2);
			started = true;
		}
	}

	/** All opaque terrain of the frame is drawn, by one pass or two. */
	void end(RenderPass pass) {
		if (started) {
			started = false;
			pass.writeTimestamp(pool, slot * 2 + 1);
			kind[slot] = sampleKind;
		}
	}

	/** Measured, and the answer was no. */
	boolean ruledOut() {
		return !probing && !culling && lastProbe != 0L;
	}

	/** Not in use now (off, or the GPU is not the limit): measure again as soon as it is. */
	void idle() {
		probing = false;
		started = false;
		sampleKind = 0;
		lastProbe = 0L;
	}

	void close() {
		idle();
		if (pool != null) {
			pool.close();
			pool = null;
		}
	}

	/** Terrain time on the GPU at the last measurement, in milliseconds: without and with culling. */
	double[] lastMillis() {
		return new double[] {lastWithout / 1.0e6, lastWith / 1.0e6};
	}
}
