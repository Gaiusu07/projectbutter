package com.butter.opt.server;

import com.butter.config.ButterConfigManager;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiSection;
import net.minecraft.world.entity.ai.village.poi.PoiType;

import java.util.Locale;
import java.util.Optional;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Faster point-of-interest searches (beds, job sites, bells, beehives, nether portals, lightning rods),
 * after Lithium's {@code ai.poi}, with vanilla's results.
 *
 * <p>Every POI search walks chunk columns, and for each column asks the POI storage for every one of its
 * sections (24 in the overworld), one map lookup each, through several streams. Almost all of those
 * sections hold nothing. POI sections are never unloaded and are only added in two places (loading a
 * column and creating a section), so Butter keeps, per loaded column, a bit mask of which sections exist (64 sections per word, so tall worlds such as 2032 World Height are covered too)
 * and visits only those, from bottom to top like vanilla. Columns not loaded yet go through vanilla,
 * which loads them exactly as before. A nether portal search (radius 128) goes from about 26 000 lookups
 * to about 1 100.
 */
public final class PoiTweaks {
	private static long columnsFast;
	private static long columnsEmpty;
	private static long columnsVanilla;

	private PoiTweaks() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.server.fastPoiSearch && !ServerTweaks.LITHIUM;
	}

	/** Vanilla's {@code getInChunk}, or null when the column must go through vanilla. */
	@SuppressWarnings("unchecked")
	public static Stream<PoiRecord> inChunk(PoiManager manager, Predicate<Holder<PoiType>> type, int chunkX, int chunkZ, PoiManager.Occupancy occupancy) {
		PoiColumns<PoiSection> columns = (PoiColumns<PoiSection>) (Object) manager;
		long[] mask = columns.butter$columnMask(chunkX, chunkZ);
		if (mask == null) {
			columnsVanilla++;
			return null;
		}
		if (isEmpty(mask)) {
			columnsEmpty++;
			return Stream.empty();
		}
		columnsFast++;
		return StreamSupport.stream(new Sections(columns, chunkX, chunkZ), false)
			.flatMap(section -> section.getRecords(type, occupancy));
	}

	private static boolean isEmpty(long[] mask) {
		for (long w : mask) {
			if (w != 0L) {
				return false;
			}
		}
		return true;
	}

	/** The existing sections of a column, bottom to top, reading the mask again at each step like vanilla's lazy walk. */
	private static final class Sections extends Spliterators.AbstractSpliterator<PoiSection> {
		private final PoiColumns<PoiSection> columns;
		private final int chunkX;
		private final int chunkZ;
		private int next;

		Sections(PoiColumns<PoiSection> columns, int chunkX, int chunkZ) {
			super(Long.MAX_VALUE, Spliterator.ORDERED | Spliterator.NONNULL);
			this.columns = columns;
			this.chunkX = chunkX;
			this.chunkZ = chunkZ;
		}

		@Override
		public boolean tryAdvance(Consumer<? super PoiSection> action) {
			while (true) {
				long[] mask = this.columns.butter$columnMask(this.chunkX, this.chunkZ);
				if (mask == null) {
					return false;
				}
				int word = this.next >>> 6;
				long remaining = 0L;
				while (word < mask.length) {
					remaining = mask[word] & (-1L << (this.next & 63));
					if (remaining != 0L) {
						break;
					}
					word++;
					this.next = word << 6;
				}
				if (remaining == 0L) {
					return false;
				}
				int index = (word << 6) + Long.numberOfTrailingZeros(remaining);
				this.next = index + 1;
				long key = SectionPos.asLong(this.chunkX, this.columns.butter$minSectionY() + index, this.chunkZ);
				Optional<PoiSection> section = this.columns.butter$section(key);
				if (section != null && section.isPresent()) {
					action.accept(section.get());
					return true;
				}
			}
		}
	}

	public static long[] beginBench() {
		return new long[]{columnsFast, columnsEmpty, columnsVanilla};
	}

	public static String statsText(long[] start) {
		if (ServerTweaks.LITHIUM) {
			return "Busca de POI -> feito pelo Lithium" + System.lineSeparator();
		}
		if (!isEnabled()) {
			return "Busca de POI -> desligado" + System.lineSeparator();
		}
		return String.format(Locale.ROOT, "Busca de POI -> colunas: %d vazias puladas, %d só nas seções com POI, %d pelo vanilla (ainda não carregadas)%n",
			columnsEmpty - start[1], columnsFast - start[0], columnsVanilla - start[2]);
	}
}
