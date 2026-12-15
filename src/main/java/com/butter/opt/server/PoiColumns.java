package com.butter.opt.server;

import java.util.Optional;

/** Duck interface on {@code SectionStorage}: which sections of a chunk column hold data ({@link PoiTweaks}). */
public interface PoiColumns<R> {
	/**
	 * Bit {@code (y - minSectionY) % 64} of word {@code (y - minSectionY) / 64} set when that section exists
	 * (one word per 64 sections, so any world height); null when the column is not loaded yet. The array is
	 * live: it changes in place as sections are created.
	 */
	long[] butter$columnMask(int chunkX, int chunkZ);

	int butter$minSectionY();

	Optional<R> butter$section(long sectionKey);
}
