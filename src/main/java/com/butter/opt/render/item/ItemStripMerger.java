package com.butter.opt.render.item;

/**
 * Joins the 1-pixel side faces of an extruded item sprite into strips (pure logic, no game types).
 *
 * <p>Edge flags are per pixel, row-major ({@code y * width + x}). Faces looking up or down are
 * joined along rows, faces looking left or right along columns; each run of consecutive flagged
 * pixels becomes one strip {@code (anchor, min, max)}: the row (or column) and the first and last
 * pixel of the run, inclusive. Every flagged pixel ends up in exactly one strip.
 */
public final class ItemStripMerger {
	private ItemStripMerger() {
	}

	/**
	 * @param alongRows true to join along x within each row (up/down faces), false along y within
	 *                  each column (left/right faces)
	 * @return strips as consecutive {@code anchor, min, max} triples
	 */
	public static int[] merge(boolean[] flags, int width, int height, boolean alongRows) {
		int[] out = new int[16];
		int n = 0;
		int lines = alongRows ? height : width;
		int length = alongRows ? width : height;
		for (int line = 0; line < lines; line++) {
			int start = -1;
			for (int i = 0; i <= length; i++) {
				boolean set = i < length && flags[alongRows ? line * width + i : i * width + line];
				if (set && start < 0) {
					start = i;
				} else if (!set && start >= 0) {
					if (n + 3 > out.length) {
						out = java.util.Arrays.copyOf(out, out.length * 2);
					}
					out[n++] = line;
					out[n++] = start;
					out[n++] = i - 1;
					start = -1;
				}
			}
		}
		return java.util.Arrays.copyOf(out, n);
	}
}
