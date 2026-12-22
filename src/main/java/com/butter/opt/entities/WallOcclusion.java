package com.butter.opt.entities;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;

/**
 * Whether solid blocks stand between the camera and a box, whichever line one looks along. Worked out from the
 * blocks themselves, so it holds for the frame being built, while moving, on any graphics API.
 *
 * <p>The box's face is split into cells. Each one-block-thick slab of the world between the camera and the box
 * covers the cells whose lines of sight all pass inside solid blocks in that slab; the box is hidden once every
 * cell is covered, by one slab or by several. Lines are bounded from outside (a block counts if any line of the
 * cell could touch it), so a gap of any size keeps the box visible. That is the difference from casting a few rays.
 *
 * <p>The camera is taken as a small volume rather than a point: it covers view bobbing and lets an answer be
 * kept while the camera barely moves. Render thread only.
 */
final class WallOcclusion {
	/** How far the camera may go before kept answers are dropped. */
	private static final double EYE_MOVE = 0.1;
	/** The most view bobbing shifts the view, sideways and up. */
	private static final double BOB_SIDE = 0.06;
	private static final double BOB_UP = 0.11;
	private static final double CELL_SIZE = 0.5;
	private static final int MAX_CELLS = 8;
	/** A slab whose slice is wider than this is skipped: seen so obliquely that another axis does better. */
	private static final int MAX_SLICE = 24;

	private ClientLevel level;
	private double camX = Double.NaN;
	private double camY;
	private double camZ;
	private boolean usable;
	/** The camera's volume, x y z. */
	private final double[] eyeMin = new double[3];
	private final double[] eyeMax = new double[3];
	private double anchorX = Double.NaN;
	private double anchorY;
	private double anchorZ;
	private int version;

	private final double[] boxMin = new double[3];
	private final double[] boxMax = new double[3];
	private final int[] block = new int[3];
	private final int[] rows = new int[MAX_SLICE];
	private final int[] cellColumns = new int[MAX_CELLS];

	private int sectionX;
	private int sectionY;
	private int sectionZ;
	private boolean sectionKnown;
	private LevelChunkSection section;

	/** Call before testing: false when nothing can be told to be hidden (the camera is inside a block). */
	boolean setCamera(ClientLevel level, Vec3 cam) {
		if (level == this.level && cam.x == camX && cam.y == camY && cam.z == camZ) {
			return usable;
		}
		boolean newLevel = level != this.level;
		this.level = level;
		camX = cam.x;
		camY = cam.y;
		camZ = cam.z;
		if (newLevel || !(Math.abs(camX - anchorX) <= EYE_MOVE && Math.abs(camY - anchorY) <= EYE_MOVE && Math.abs(camZ - anchorZ) <= EYE_MOVE)) {
			anchorX = camX;
			anchorY = camY;
			anchorZ = camZ;
			double side = EYE_MOVE + BOB_SIDE;
			double up = EYE_MOVE + BOB_UP;
			eyeMin[0] = camX - side;
			eyeMin[1] = camY - up;
			eyeMin[2] = camZ - side;
			eyeMax[0] = camX + side;
			eyeMax[1] = camY + up;
			eyeMax[2] = camZ + side;
			version++;
		}
		sectionKnown = false;
		usable = Double.isFinite(camX) && Double.isFinite(camY) && Double.isFinite(camZ)
			&& !isSolid(floor(camX), floor(camY), floor(camZ));
		sectionKnown = false;
		return usable;
	}

	/** Solid blocks are gone somewhere: kept answers no longer hold. */
	void onBlocksOpened() {
		version++;
	}

	/** Changes whenever an earlier "hidden" may no longer be true for a box that stayed in place. */
	int version() {
		return version;
	}

	/**
	 * After {@link #setCamera} returned true.
	 *
	 * @param firstAxis the axis (0 to 2) to try first, such as the one that worked last time; -1 for the best guess
	 * @return the axis along which the box is hidden, or -1 when it may be visible
	 */
	int hiddenAlong(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, int firstAxis) {
		boxMin[0] = minX;
		boxMin[1] = minY;
		boxMin[2] = minZ;
		boxMax[0] = maxX;
		boxMax[1] = maxY;
		boxMax[2] = maxZ;
		sectionKnown = false; // chunks may have been swapped since the last call
		if (firstAxis >= 0 && isHiddenAlong(firstAxis)) {
			return firstAxis;
		}
		// Most visible boxes are told apart by one open line, far cheaper than ruling out every line.
		double midX = (minX + maxX) * 0.5;
		double midZ = (minZ + maxZ) * 0.5;
		if (isLineOpen(midX, (minY + maxY) * 0.5, midZ) || isLineOpen(midX, maxY - 0.1, midZ)) {
			return -1;
		}
		// The axis with the longest way to go first: its slabs are crossed the most directly.
		int tried = firstAxis >= 0 ? 1 << firstAxis : 0;
		for (int n = 0; n < 3; n++) {
			int best = -1;
			double bestGap = 1.0;
			for (int axis = 0; axis < 3; axis++) {
				double gap = Math.max(boxMin[axis] - eyeMax[axis], eyeMin[axis] - boxMax[axis]);
				if ((tried & 1 << axis) == 0 && gap > bestGap) {
					best = axis;
					bestGap = gap;
				}
			}
			if (best < 0) {
				return -1;
			}
			tried |= 1 << best;
			if (isHiddenAlong(best)) {
				return best;
			}
		}
		return -1;
	}

	/** Whether the straight line from the camera to a point crosses no solid block. */
	private boolean isLineOpen(double toX, double toY, double toZ) {
		int x = floor(camX);
		int y = floor(camY);
		int z = floor(camZ);
		double wayX = toX - camX;
		double wayY = toY - camY;
		double wayZ = toZ - camZ;
		int stepX = wayX > 0.0 ? 1 : -1;
		int stepY = wayY > 0.0 ? 1 : -1;
		int stepZ = wayZ > 0.0 ? 1 : -1;
		// Share of the way, 0 to 1, at which the line enters the next block along each axis.
		double eachX = 1.0 / Math.abs(wayX);
		double eachY = 1.0 / Math.abs(wayY);
		double eachZ = 1.0 / Math.abs(wayZ);
		double nextX = wayX == 0.0 ? 2.0 : (wayX > 0.0 ? x + 1 - camX : camX - x) * eachX;
		double nextY = wayY == 0.0 ? 2.0 : (wayY > 0.0 ? y + 1 - camY : camY - y) * eachY;
		double nextZ = wayZ == 0.0 ? 2.0 : (wayZ > 0.0 ? z + 1 - camZ : camZ - z) * eachZ;
		while (true) {
			if (nextX <= nextY && nextX <= nextZ) {
				if (nextX > 1.0) {
					return true;
				}
				x += stepX;
				nextX += eachX;
			} else if (nextY <= nextZ) {
				if (nextY > 1.0) {
					return true;
				}
				y += stepY;
				nextY += eachY;
			} else {
				if (nextZ > 1.0) {
					return true;
				}
				z += stepZ;
				nextZ += eachZ;
			}
			if (isSolid(x, y, z)) {
				return false;
			}
		}
	}

	private boolean isHiddenAlong(int axis) {
		// Along the axis everything is mirrored when needed, so that the box lies ahead of the camera.
		boolean ahead = boxMin[axis] > eyeMax[axis];
		double e0 = ahead ? eyeMin[axis] : -eyeMax[axis];
		double e1 = ahead ? eyeMax[axis] : -eyeMin[axis];
		double t0 = ahead ? boxMin[axis] : -boxMax[axis];
		double t1 = ahead ? boxMax[axis] : -boxMin[axis];
		if (t0 <= e1) {
			return false;
		}
		int u = axis == 0 ? 2 : 0;
		int v = axis == 1 ? 2 : 1;
		double eu0 = eyeMin[u];
		double eu1 = eyeMax[u];
		double ev0 = eyeMin[v];
		double ev1 = eyeMax[v];
		double tu0 = boxMin[u];
		double tv0 = boxMin[v];
		int cellsU = cells(boxMax[u] - tu0);
		int cellsV = cells(boxMax[v] - tv0);
		double stepU = (boxMax[u] - tu0) / cellsU;
		double stepV = (boxMax[v] - tv0) / cellsV;
		int count = cellsU * cellsV;
		long all = count == 64 ? -1L : (1L << count) - 1L;
		long covered = 0L;
		// Slabs start past the camera, which is in open air, and no later than the box: a part of the box inside
		// solid blocks is as hidden as one behind them.
		int last = floor(t0);
		for (int slab = floor(e0) + 1; slab <= last; slab++) {
			// How far along the way to the box, 0 to 1, lines are while inside this slab.
			double s0 = Math.max(0.0, (slab - e1) / (t1 - e1));
			double s1 = Math.min(1.0, (slab + 1 - e0) / (t0 - e0));
			int u0 = low(eu0, tu0, s0, s1);
			int v0 = low(ev0, tv0, s0, s1);
			int width = high(eu1, boxMax[u], s0, s1) - u0 + 1;
			int height = high(ev1, boxMax[v], s0, s1) - v0 + 1;
			if (width > MAX_SLICE || height > MAX_SLICE) {
				continue;
			}
			block[axis] = ahead ? slab : -slab - 1;
			int any = 0;
			for (int row = 0; row < height; row++) {
				block[v] = v0 + row;
				int bits = 0;
				for (int column = 0; column < width; column++) {
					block[u] = u0 + column;
					if (isSolid(block[0], block[1], block[2])) {
						bits |= 1 << column;
					}
				}
				rows[row] = bits;
				any |= bits;
			}
			if (any == 0) {
				continue;
			}
			for (int cell = 0; cell < cellsU; cell++) {
				int from = low(eu0, tu0 + cell * stepU, s0, s1) - u0;
				int to = high(eu1, tu0 + (cell + 1) * stepU, s0, s1) - u0;
				cellColumns[cell] = (2 << to) - (1 << from);
			}
			for (int cell = 0; cell < cellsV; cell++) {
				int from = Math.max(0, low(ev0, tv0 + cell * stepV, s0, s1) - v0);
				int to = Math.min(height - 1, high(ev1, tv0 + (cell + 1) * stepV, s0, s1) - v0);
				int solid = any;
				for (int row = from; row <= to && solid != 0; row++) {
					solid &= rows[row];
				}
				if (solid == 0) {
					continue;
				}
				for (int column = 0; column < cellsU; column++) {
					if ((cellColumns[column] & ~solid) == 0) {
						covered |= 1L << (cell * cellsU + column);
					}
				}
			}
			if (covered == all) {
				return true;
			}
		}
		return false;
	}

	private static int cells(double size) {
		return Math.max(1, Math.min(MAX_CELLS, (int) Math.ceil(size / CELL_SIZE)));
	}

	/** Lowest block that lines from {@code eye} to {@code target} touch between the two points of the way. */
	private static int low(double eye, double target, double s0, double s1) {
		double way = target - eye;
		return floor(eye + way * (way < 0.0 ? s1 : s0) - 1.0e-6);
	}

	private static int high(double eye, double target, double s0, double s1) {
		double way = target - eye;
		return floor(eye + way * (way > 0.0 ? s1 : s0) + 1.0e-6);
	}

	private static int floor(double v) {
		int i = (int) v;
		return v < i ? i - 1 : i;
	}

	/** Same rule the game uses to leave out faces: a full, opaque block. Anything unknown is open. */
	private boolean isSolid(int x, int y, int z) {
		int sx = x >> 4;
		int sy = y >> 4;
		int sz = z >> 4;
		if (!sectionKnown || sx != sectionX || sy != sectionY || sz != sectionZ) {
			sectionX = sx;
			sectionY = sy;
			sectionZ = sz;
			sectionKnown = true;
			section = null;
			int index = level.getSectionIndexFromSectionY(sy);
			if (index >= 0 && index < level.getSectionsCount()
				&& level.getChunkSource().getChunk(sx, sz, ChunkStatus.FULL, false) instanceof LevelChunk chunk) {
				LevelChunkSection found = chunk.getSection(index);
				section = found.hasOnlyAir() ? null : found;
			}
		}
		return section != null && section.getBlockState(x & 15, y & 15, z & 15).isSolidRender();
	}

	void reset() {
		level = null;
		section = null;
		sectionKnown = false;
		camX = Double.NaN;
		anchorX = Double.NaN;
		version++;
	}
}
