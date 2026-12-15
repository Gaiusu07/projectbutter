package com.butter.opt.visibility;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.core.Direction;

/**
 * 64-bit bitwise representation of a subchunk's 6x6 directional face-to-face
 * occlusion matrix (bits {@code 0..35} packed into a single primitive {@code long}).
 */
public final class BitwiseVisibilityMask {
	private static final int FACE_COUNT = 6;
	public static final int ALL_FACES_6BIT = 0x3F;
	public static final long ALL_VISIBLE_MASK = (1L << 36) - 1L;
	public static final long NONE_VISIBLE_MASK = 0L;

	private static final long BIT_UP_DOWN = pairMask(Direction.UP, Direction.DOWN);
	private static final long VERTICAL_OPEN_UP_MASK;
	private static final long VERTICAL_OPEN_DOWN_MASK;
	private static final long[] INCOMING_TO_DIR = new long[FACE_COUNT];

	static {
		Direction[] horiz = {Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};

		long openUp = BIT_UP_DOWN;
		long openDown = BIT_UP_DOWN;
		for (Direction h : horiz) {
			openUp |= bit(Direction.UP, h);
			openDown |= bit(Direction.DOWN, h);
		}
		VERTICAL_OPEN_UP_MASK = openUp;
		VERTICAL_OPEN_DOWN_MASK = openDown;

		for (Direction stepDir : Direction.values()) {
			long mask = 0L;
			for (Direction face : Direction.values()) {
				if (face != stepDir) {
					mask |= bit(face, stepDir);
				}
			}
			INCOMING_TO_DIR[stepDir.ordinal()] = mask;
		}
	}

	private BitwiseVisibilityMask() {
	}

	/**
	 * Implemented via mixin on {@code VisibilitySet} and {@code CompiledSectionMesh}
	 * to expose the packed 64-bit visibility matrix in O(1).
	 */
	public interface Holder {
		long butter$getVisibilityBitmask();

		default void butter$setVisibilityBitmask(long mask) {
		}
	}

	public static boolean isEnabled() {
		ButterConfig config = ButterConfigManager.get();
		return config.general.modEnabled && config.visibility.bitwiseVisibilityGraph;
	}

	public static long bit(Direction from, Direction to) {
		return 1L << (from.ordinal() * FACE_COUNT + to.ordinal());
	}

	public static long pairMask(Direction a, Direction b) {
		return bit(a, b) | bit(b, a);
	}

	public static boolean canSee(long mask, Direction from, Direction to) {
		return (mask & bit(from, to)) != 0L;
	}

	public static boolean hasVerticalOpeningTowardCamera(long mask, boolean sectionBelowCamera) {
		long testMask = sectionBelowCamera ? VERTICAL_OPEN_UP_MASK : VERTICAL_OPEN_DOWN_MASK;
		return (mask & testMask) != 0L;
	}

	public static boolean hasAnyOpeningTo(long mask, Direction stepDir) {
		return (mask & INCOMING_TO_DIR[stepDir.ordinal()]) != 0L;
	}

	/**
	 * Returns the 6-bit mask of reachable exit directions when entering a section from
	 * {@code entryDirOrdinal} (or {@link #ALL_FACES_6BIT} for unaligned seed sections).
	 */
	public static int exitFacesFrom(long mask, int entryDirOrdinal) {
		if (entryDirOrdinal < 0 || entryDirOrdinal >= FACE_COUNT) {
			return ALL_FACES_6BIT;
		}
		return (int) ((mask >>> (entryDirOrdinal * FACE_COUNT)) & 0x3FL);
	}

	public static long fromSectionMesh(SectionMesh mesh) {
		if (mesh == null) {
			return ALL_VISIBLE_MASK;
		}
		if (mesh instanceof Holder holder) {
			return holder.butter$getVisibilityBitmask();
		}
		long mask = 0L;
		Direction[] dirs = Direction.values();
		for (Direction from : dirs) {
			for (Direction to : dirs) {
				if (mesh.facesCanSeeEachother(from, to)) {
					mask |= bit(from, to);
				}
			}
		}
		return mask;
	}
}
