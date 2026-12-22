package com.butter.opt.chunk.region;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.IntConsumer;

/**
 * A few threads that help the render thread build the terrain draw list. Apart from the threads that build chunks,
 * which are busy for milliseconds at a time: this work lasts a fraction of one, and the render thread waits for it.
 *
 * <p>The render thread takes pieces of work like any helper, so a helper that wakes up late costs nothing.
 */
final class DrawListThreads {
	/** How long a helper looks for more work before going to sleep: enough for the gap between two steps of one list. */
	private static final long LINGER_NANOS = 30_000L;
	private static final long YIELD_AFTER_NANOS = 100_000L;
	private static final int MAX_PIECES = 0xFFFF;

	private final Thread[] helpers;
	private final AtomicInteger[] asleep;
	/** Round number (32 bits), pieces in it (16), next piece to take (16). */
	private final AtomicLong state = new AtomicLong();
	private final AtomicInteger unfinished = new AtomicInteger();
	private volatile IntConsumer work;
	private volatile Throwable failure;

	private DrawListThreads(int count) {
		helpers = new Thread[count];
		asleep = new AtomicInteger[count];
		for (int i = 0; i < count; i++) {
			int id = i;
			asleep[i] = new AtomicInteger();
			helpers[i] = new Thread(() -> help(id), "Butter Draw List " + (i + 1));
			helpers[i].setDaemon(true);
			// The frame waits for these; the chunk builders can wait for the frame.
			helpers[i].setPriority(Thread.NORM_PRIORITY + 2);
			helpers[i].start();
		}
	}

	/** Null on computers with too few cores to spare any. */
	static DrawListThreads createForThisComputer() {
		int cores = Runtime.getRuntime().availableProcessors();
		return cores < 6 ? null : new DrawListThreads(cores < 8 ? 1 : 2);
	}

	/** Runs {@code piece} for 0 to {@code count - 1}, each once, in any order and on any of the threads; returns when all are done. */
	void run(IntConsumer piece, int count) {
		if (count <= 1 || count > MAX_PIECES) {
			for (int i = 0; i < count; i++) {
				piece.accept(i);
			}
			return;
		}
		work = piece;
		failure = null;
		unfinished.set(count);
		state.set((((state.get() >>> 32) + 1L) << 32) | ((long) count << 16));
		for (int i = 0; i < helpers.length; i++) {
			if (asleep[i].get() != 0 && asleep[i].compareAndSet(1, 0)) {
				LockSupport.unpark(helpers[i]);
			}
		}
		while (takeOne()) {
			// Until none is left to take.
		}
		if (unfinished.get() > 0) {
			long start = System.nanoTime();
			while (unfinished.get() > 0) {
				if (System.nanoTime() - start > YIELD_AFTER_NANOS) {
					Thread.yield();
				} else {
					Thread.onSpinWait();
				}
			}
		}
		work = null;
		Throwable failed = failure;
		if (failed != null) {
			failure = null;
			throw new IllegalStateException("building the draw list: " + failed, failed);
		}
	}

	/** A piece taken keeps its round open, so what is read after taking it belongs to that round. */
	private boolean takeOne() {
		long now = state.get();
		if (!hasWork(now)) {
			return false;
		}
		if (!state.compareAndSet(now, now + 1L)) {
			return true;
		}
		try {
			work.accept((int) now & 0xFFFF);
		} catch (Throwable t) {
			failure = t;
		} finally {
			unfinished.decrementAndGet();
		}
		return true;
	}

	private static boolean hasWork(long state) {
		return ((int) state & 0xFFFF) < ((int) state >>> 16);
	}

	private void help(int id) {
		long idleSince = System.nanoTime();
		while (true) {
			if (takeOne()) {
				idleSince = System.nanoTime();
				continue;
			}
			if (System.nanoTime() - idleSince < LINGER_NANOS) {
				Thread.onSpinWait();
				continue;
			}
			asleep[id].set(1);
			if (!hasWork(state.get())) {
				while (asleep[id].get() != 0) {
					LockSupport.park(this);
				}
			}
			asleep[id].set(0);
			idleSince = System.nanoTime();
		}
	}
}
