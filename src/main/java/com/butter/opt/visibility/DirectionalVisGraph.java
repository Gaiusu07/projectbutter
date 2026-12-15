package com.butter.opt.visibility;

import com.butter.opt.chunk.mesh.ButterSectionSlice;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Arrays;

/**
 * Computes compact 36-bit directional connectivity masks for 16x16x16 sections using a
 * thread-local primitive flood-fill over {@link ButterSectionSlice}, replacing per-block
 * vanilla {@code VisGraph} allocations during worker meshing.
 */
public final class DirectionalVisGraph {
	private static final int SECTION_SIDE = 16;
	private static final int SECTION_PLANE = SECTION_SIDE * SECTION_SIDE;
	private static final int SECTION_VOLUME = SECTION_SIDE * SECTION_SIDE * SECTION_SIDE;
	private static final int MIN_CUT_OPAQUE_BLOCKS = SECTION_PLANE; // 256 blocks minimum to separate any face pair

	private static final int DIR_COUNT = 6;
	private static final Direction[] ALL_DIRS = Direction.values();
	private static final int DOWN_BIT = 1 << Direction.DOWN.ordinal();
	private static final int UP_BIT = 1 << Direction.UP.ordinal();
	private static final int NORTH_BIT = 1 << Direction.NORTH.ordinal();
	private static final int SOUTH_BIT = 1 << Direction.SOUTH.ordinal();
	private static final int WEST_BIT = 1 << Direction.WEST.ordinal();
	private static final int EAST_BIT = 1 << Direction.EAST.ordinal();

	private static final ThreadLocal<FloodScratch> SCRATCH = ThreadLocal.withInitial(FloodScratch::new);

	private DirectionalVisGraph() {
	}

	/**
	 * Computes the 36-bit face-to-face visibility mask directly from an 18x18x18
	 * immutable {@link ButterSectionSlice} snapshot on the worker meshing thread.
	 */
	public static long computeVisibilityBitmask(ButterSectionSlice slice) {
		if (slice == null) {
			return BitwiseVisibilityMask.ALL_VISIBLE_MASK;
		}

		FloodScratch scratch = SCRATCH.get();
		byte[] grid = scratch.grid;
		int opaqueCount = 0;

		final BlockState[] states = slice.blockStates;
		for (int ly = 0; ly < SECTION_SIDE; ly++) {
			int yBase = ly << 8;
			for (int lz = 0; lz < SECTION_SIDE; lz++) {
				int yzBase = yBase | (lz << 4);
				for (int lx = 0; lx < SECTION_SIDE; lx++) {
					BlockState state = states[slice.localIndex(lx, ly, lz)];
					if (state != null && state.isSolidRender()) {
						grid[yzBase | lx] = 1;
						opaqueCount++;
					} else {
						grid[yzBase | lx] = 0;
					}
				}
			}
		}

		if (opaqueCount < MIN_CUT_OPAQUE_BLOCKS) {
			return BitwiseVisibilityMask.ALL_VISIBLE_MASK;
		}
		if (opaqueCount >= SECTION_VOLUME) {
			return BitwiseVisibilityMask.NONE_VISIBLE_MASK;
		}

		int[] queue = scratch.queue;
		long resultMask = BitwiseVisibilityMask.NONE_VISIBLE_MASK;

		for (int startIdx = 0; startIdx < SECTION_VOLUME; startIdx++) {
			if (grid[startIdx] != 0) {
				continue;
			}
			int startX = startIdx & 15;
			int startZ = (startIdx >> 4) & 15;
			int startY = (startIdx >> 8) & 15;
			// Only start flood-fills from non-opaque boundary voxels; interior sealed pockets cannot connect faces.
			if (startX != 0 && startX != 15 && startZ != 0 && startZ != 15 && startY != 0 && startY != 15) {
				continue;
			}

			int touchedFaces = floodFillComponent(grid, queue, startIdx);
			resultMask |= packConnectedFaces(touchedFaces);
			if (resultMask == BitwiseVisibilityMask.ALL_VISIBLE_MASK) {
				return BitwiseVisibilityMask.ALL_VISIBLE_MASK;
			}
		}

		return resultMask;
	}

	/**
	 * Converts a 36-bit mask into a vanilla-compatible {@link VisibilitySet} backed by
	 * {@link BitwiseVisibilityMask.Holder}.
	 */
	public static VisibilitySet toVisibilitySet(long mask) {
		VisibilitySet set = new VisibilitySet();
		if (set instanceof BitwiseVisibilityMask.Holder holder) {
			holder.butter$setVisibilityBitmask(mask);
			return set;
		}
		if (mask == BitwiseVisibilityMask.ALL_VISIBLE_MASK) {
			set.setAll(true);
			return set;
		}
		set.setAll(false);
		for (int i = 0; i < DIR_COUNT; i++) {
			Direction from = ALL_DIRS[i];
			for (int j = i; j < DIR_COUNT; j++) {
				Direction to = ALL_DIRS[j];
				if (BitwiseVisibilityMask.canSee(mask, from, to)) {
					set.set(from, to, true);
				}
			}
		}
		return set;
	}

	/**
	 * Returns a 6-bit mask of directions pointing away from (or level with) the camera section.
	 * Sections within 2 sections of the camera allow all directions so nearby geometry and caves stay seamless.
	 */
	public static int outwardDirectionMask(
		int secX,
		int secY,
		int secZ,
		int camSecX,
		int camSecY,
		int camSecZ
	) {
		int dx = secX - camSecX;
		int dy = secY - camSecY;
		int dz = secZ - camSecZ;
		if (Math.abs(dx) <= 2 && Math.abs(dy) <= 2 && Math.abs(dz) <= 2) {
			return BitwiseVisibilityMask.ALL_FACES_6BIT;
		}
		int mask = BitwiseVisibilityMask.ALL_FACES_6BIT;
		if (dx > 1) {
			mask &= ~WEST_BIT;
		} else if (dx < -1) {
			mask &= ~EAST_BIT;
		}
		if (dy > 1) {
			mask &= ~DOWN_BIT;
		} else if (dy < -1) {
			mask &= ~UP_BIT;
		}
		if (dz > 1) {
			mask &= ~NORTH_BIT;
		} else if (dz < -1) {
			mask &= ~SOUTH_BIT;
		}
		return mask;
	}

	private static int floodFillComponent(byte[] grid, int[] queue, int startIdx) {
		int head = 0;
		int tail = 0;
		grid[startIdx] = 2;
		queue[tail++] = startIdx;
		int faces = 0;

		while (head < tail) {
			int idx = queue[head++];
			int lx = idx & 15;
			int lz = (idx >> 4) & 15;
			int ly = (idx >> 8) & 15;

			if (ly == 0) {
				faces |= DOWN_BIT;
			} else if (ly == 15) {
				faces |= UP_BIT;
			}
			if (lz == 0) {
				faces |= NORTH_BIT;
			} else if (lz == 15) {
				faces |= SOUTH_BIT;
			}
			if (lx == 0) {
				faces |= WEST_BIT;
			} else if (lx == 15) {
				faces |= EAST_BIT;
			}

			if (lx > 0) {
				int n = idx - 1;
				if (grid[n] == 0) {
					grid[n] = 2;
					queue[tail++] = n;
				}
			}
			if (lx < 15) {
				int n = idx + 1;
				if (grid[n] == 0) {
					grid[n] = 2;
					queue[tail++] = n;
				}
			}
			if (lz > 0) {
				int n = idx - 16;
				if (grid[n] == 0) {
					grid[n] = 2;
					queue[tail++] = n;
				}
			}
			if (lz < 15) {
				int n = idx + 16;
				if (grid[n] == 0) {
					grid[n] = 2;
					queue[tail++] = n;
				}
			}
			if (ly > 0) {
				int n = idx - 256;
				if (grid[n] == 0) {
					grid[n] = 2;
					queue[tail++] = n;
				}
			}
			if (ly < 15) {
				int n = idx + 256;
				if (grid[n] == 0) {
					grid[n] = 2;
					queue[tail++] = n;
				}
			}
		}

		return faces;
	}

	private static long packConnectedFaces(int touchedFaces) {
		if (touchedFaces == 0) {
			return 0L;
		}
		if (touchedFaces == BitwiseVisibilityMask.ALL_FACES_6BIT) {
			return BitwiseVisibilityMask.ALL_VISIBLE_MASK;
		}
		long mask = 0L;
		for (int i = 0; i < DIR_COUNT; i++) {
			if ((touchedFaces & (1 << i)) == 0) {
				continue;
			}
			int rowBase = i * DIR_COUNT;
			for (int j = 0; j < DIR_COUNT; j++) {
				if ((touchedFaces & (1 << j)) != 0) {
					mask |= 1L << (rowBase + j);
				}
			}
		}
		return mask;
	}

	private static final class FloodScratch {
		final byte[] grid = new byte[SECTION_VOLUME];
		final int[] queue = new int[SECTION_VOLUME];

		FloodScratch() {
			Arrays.fill(grid, (byte) 0);
		}
	}
}
