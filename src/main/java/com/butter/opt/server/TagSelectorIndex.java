package com.butter.opt.server;

import com.butter.config.ButterConfigManager;
import com.butter.mixin.server.tags.EntitySectionManagerLookupAccessor;
import com.butter.mixin.server.collision.ServerLevelEntitiesAccessor;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityLookup;
import net.minecraft.world.level.entity.EntityTypeTest;

/**
 * Entity selectors with a tag ({@code @e[tag=foo]}), which datapacks and mod functions run every tick.
 * Without a distance or volume, vanilla tests every loaded entity of the level against the selector.
 * Butter keeps, per level, the entities grouped by tag and by type (updated whenever a tag or the level's
 * entity list changes) and tests only the smallest group the selector requires (its first tag=, its type=
 * or the types of its type=#tag), in vanilla's order, so
 * the selected entities, their order and the limit are the same.
 */
public final class TagSelectorIndex {
	private static boolean tracking;
	private static long indexed;
	private static long candidates;

	private TagSelectorIndex() {
	}

	/** Called when an entity gets its tracking tag set: the index is complete only if every entity does. */
	public static void trackingWorks() {
		tracking = true;
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return tracking && config.general.modEnabled && config.server.tagSelectorIndex;
	}

	/**
	 * Vanilla's {@code ServerLevel.getEntities(type, predicate, result, maxResults)} over the entities that
	 * carry {@code tag}; false when the index cannot answer (vanilla runs instead).
	 */
	@SuppressWarnings({"unchecked", "rawtypes"})
	public static boolean addEntities(ServerLevel level, String tag, net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<?>> typeTag,
		EntityTypeTest<Entity, ?> type, Predicate<Entity> predicate, List<Entity> result, int maxResults) {
		EntityLookup<?> lookup = ((EntitySectionManagerLookupAccessor) ((ServerLevelEntitiesAccessor) level).butter$entityManager()).butter$visibleEntities();
		TagIndexedLookup index = (TagIndexedLookup) lookup;
		Entity[] ordered = null;
		if (tag != null) {
			ordered = index.butter$taggedOrdered(tag);
		}
		if (type instanceof net.minecraft.world.entity.EntityType<?> exact) {
			Entity[] ofType = index.butter$ofTypeOrdered(exact);
			if (ordered == null || ofType.length < ordered.length) {
				ordered = ofType;
			}
		} else if (typeTag != null) {
			int size = 0;
			for (net.minecraft.core.Holder<net.minecraft.world.entity.EntityType<?>> holder : net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getTagOrEmpty(typeTag)) {
				size += index.butter$ofTypeOrdered(holder.value()).length;
			}
			if (ordered == null || size < ordered.length) {
				Entity[] union = new Entity[size];
				int n = 0;
				int groups = 0;
				for (net.minecraft.core.Holder<net.minecraft.world.entity.EntityType<?>> holder : net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getTagOrEmpty(typeTag)) {
					Entity[] ofType = index.butter$ofTypeOrdered(holder.value());
					if (ofType.length > 0) {
						System.arraycopy(ofType, 0, union, n, ofType.length);
						n += ofType.length;
						groups++;
					}
				}
				if (groups > 1) {
					java.util.Arrays.sort(union, (a, b) -> Long.compare(((TaggedEntity) a).butter$lookupSequence(), ((TaggedEntity) b).butter$lookupSequence()));
				}
				ordered = union;
			}
		}
		if (ordered == null) {
			return false;
		}
		indexed++;
		candidates += ordered.length;
		for (Entity entity : ordered) {
			Entity cast = (Entity) ((EntityTypeTest) type).tryCast(entity);
			if (cast != null && predicate.test(cast)) {
				result.add(cast);
				if (result.size() >= maxResults) {
					return true;
				}
			}
		}
		return true;
	}

	/** World-exit summary line, or null when nothing went through the index. */
	public static String takeSummary() {
		if (indexed == 0) {
			return null;
		}
		String s = String.format(Locale.ROOT, "[Butter] Entity selectors answered from the tag/type index: %d (%.1f entities tested each)",
			indexed, (double) candidates / indexed);
		indexed = 0;
		candidates = 0;
		return s;
	}
}
