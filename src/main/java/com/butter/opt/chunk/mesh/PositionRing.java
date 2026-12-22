package com.butter.opt.chunk.mesh;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/**
 * Neighbour positions for one fluid renderer, used in turn instead of being created. Drawing one
 * fluid block looks at up to 30 neighbours and keeps none of the positions; the ring is longer than
 * any chain of them that is in use together.
 */
public final class PositionRing {
	private static final int SIZE = 64;

	/** Implemented by the fluid renderer. Off until asked for: only its owner knows it stays on one thread. */
	public interface User {
		void butter$reusePositions();
	}

	private final BlockPos.MutableBlockPos[] positions = new BlockPos.MutableBlockPos[SIZE];
	private int next = 0;

	public PositionRing() {
		for (int i = 0; i < SIZE; i++) {
			positions[i] = new BlockPos.MutableBlockPos();
		}
	}

	public BlockPos relative(BlockPos pos, Direction direction) {
		BlockPos.MutableBlockPos out = positions[next];
		next = (next + 1) & (SIZE - 1);
		return out.set(pos.getX() + direction.getStepX(), pos.getY() + direction.getStepY(), pos.getZ() + direction.getStepZ());
	}
}
