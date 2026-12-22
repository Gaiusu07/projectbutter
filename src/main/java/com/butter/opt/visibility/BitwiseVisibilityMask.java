package com.butter.opt.visibility;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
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

	private BitwiseVisibilityMask() {
	}

	/**
	 * Implemented via mixin on {@code VisibilitySet} to expose the packed visibility matrix.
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
}
