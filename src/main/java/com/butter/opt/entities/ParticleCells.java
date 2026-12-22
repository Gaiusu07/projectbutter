package com.butter.opt.entities;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;

/**
 * Whether particles are behind walls, asked for cubes of 8 blocks at a time, and only for cubes with enough of them
 * to be worth the question. A particle that reaches too far out of its cube is always drawn. Render thread only.
 */
final class ParticleCells {
	private static final int SHIFT = 3;
	private static final int SIZE = 1 << SHIFT;
	/** How far out of the cube the box tested reaches: the most a particle's quad and movement may. */
	private static final double REACH = 1.0;
	/** Half a quad's diagonal over its half side. */
	private static final double DIAGONAL = 1.4143;
	private static final int WORTH_ASKING = 32;
	private static final long WAIT_NANOS = 100_000_000L;
	/** While nothing is hidden, particles are looked at no more often than this. */
	private static final long LOOK_NANOS = 25_000_000L;
	/** Time per frame spent on cubes that turn out to be visible. */
	private static final long BUDGET_NANOS = 50_000L;

	private static final class Cell {
		private long frame;
		private int particles;
		private int particlesBefore;
		private boolean hidden;
		private int version;
		private int axis = -1;
		private long nextTestNanos;
	}

	private final Long2ObjectOpenHashMap<Cell> cells = new Long2ObjectOpenHashMap<>();
	private final WallOcclusion occlusion;
	/** Counts the frames in which particles are looked at. */
	private long frame;
	private boolean looking;
	private boolean anyHidden;
	private long now;
	private long spent;
	private long lastKey;
	private Cell last;
	private long hidden;

	ParticleCells(WallOcclusion occlusion) {
		this.occlusion = occlusion;
	}

	void beginFrame(long nanos) {
		looking = anyHidden || nanos - now >= LOOK_NANOS;
		if (!looking) {
			return;
		}
		anyHidden = false;
		frame++;
		now = nanos;
		spent = 0L;
		last = null;
		if ((frame & 255L) == 0L && !cells.isEmpty()) {
			cells.values().removeIf(cell -> frame - cell.frame > 255L);
		}
	}

	/** False when nothing would come of asking about this frame's particles. */
	boolean isLooking() {
		return looking;
	}

	boolean isHidden(double x, double y, double z, double xo, double yo, double zo, float size) {
		int cx = floor(x) >> SHIFT;
		int cy = floor(y) >> SHIFT;
		int cz = floor(z) >> SHIFT;
		long key = BlockPos.asLong(cx, cy, cz);
		Cell cell = last;
		if (cell == null || key != lastKey) {
			cell = cells.get(key);
			if (cell == null) {
				cell = new Cell();
				cells.put(key, cell);
			}
			last = cell;
			lastKey = key;
		}
		if (cell.frame != frame) {
			cell.particlesBefore = cell.frame == frame - 1L ? cell.particles : 0;
			cell.frame = frame;
			cell.particles = 0;
			if (cell.particlesBefore < WORTH_ASKING) {
				cell.hidden = false;
			} else if (cell.hidden ? cell.version != occlusion.version() : now >= cell.nextTestNanos && spent < BUDGET_NANOS) {
				test(cell, cx, cy, cz);
			}
			anyHidden |= cell.hidden;
		}
		cell.particles++;
		if (cell.hidden && Math.abs(size) * DIAGONAL + Math.max(Math.abs(x - xo), Math.max(Math.abs(y - yo), Math.abs(z - zo))) <= REACH) {
			hidden++;
			return true;
		}
		return false;
	}

	private void test(Cell cell, int cx, int cy, int cz) {
		double minX = (cx << SHIFT) - REACH;
		double minY = (cy << SHIFT) - REACH;
		double minZ = (cz << SHIFT) - REACH;
		double width = SIZE + 2.0 * REACH;
		long start = System.nanoTime();
		cell.axis = occlusion.hiddenAlong(minX, minY, minZ, minX + width, minY + width, minZ + width, cell.axis);
		cell.hidden = cell.axis >= 0;
		cell.version = occlusion.version();
		if (!cell.hidden) {
			spent += System.nanoTime() - start;
			cell.nextTestNanos = now + WAIT_NANOS;
		}
	}

	/** Particles not drawn so far. */
	long hiddenCount() {
		return hidden;
	}

	void clear() {
		cells.clear();
		last = null;
	}

	private static int floor(double v) {
		int i = (int) v;
		return v < i ? i - 1 : i;
	}
}
