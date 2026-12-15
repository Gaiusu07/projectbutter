package com.butter.opt.server;

import com.butter.config.ButterConfigManager;
import net.minecraft.util.Continuation;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.boss.enderdragon.EnderDragonPart;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * Faster hopper lookups for container entities, after Lithium's hopper work.
 *
 * <p>Every enabled hopper that is not cooling down looks, each tick, for a container entity (chest or
 * hopper minecart, chest boat) in the block above it, and in the block it feeds when that block holds
 * no container. Vanilla walks every entity of the nearby entity sections to find them, so a collecting
 * hopper under a mob farm checks hundreds of items and mobs twice a tick. Butter keeps the container
 * entities of each section in their own list, in the storage's order, and walks only those, with the
 * same box test and the same predicate. The list therefore holds the same entities in the same order,
 * and the random pick that follows consumes the same random number.
 */
public final class ContainerEntityIndex {
	private static final ClassValue<Boolean> CONTAINER = new ClassValue<>() {
		@Override
		protected Boolean computeValue(Class<?> type) {
			return Container.class.isAssignableFrom(type);
		}
	};

	private static long queries;
	private static long entitiesSkipped;

	private ContainerEntityIndex() {
	}

	public static boolean isContainer(Entity entity) {
		return CONTAINER.get(entity.getClass());
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.server.fastHopperEntityLookup && !ServerTweaks.LITHIUM;
	}

	/**
	 * What vanilla's {@code level.getEntities(null, box, predicate)} returns, for a predicate that only
	 * accepts containers; null when the query must go the vanilla way.
	 */
	public static List<Entity> find(Level level, Entity except, AABB box, Predicate<? super Entity> predicate) {
		if (except != null || predicate != EntitySelector.CONTAINER_ENTITY_SELECTOR || !isEnabled()) {
			return null;
		}
		EntitySectionStorage<Entity> storage = SolidEntityIndex.storageOf(level);
		if (storage == null) {
			return null;
		}
		queries++;
		List<Entity> out = new ArrayList<>();
		storage.forEachAccessibleNonEmptySection(box, section -> {
			List<Entity> containers = ((SolidSection) section).butter$containers();
			int seen = 0;
			if (containers != null) {
				seen = containers.size();
				for (int i = 0; i < seen; i++) {
					Entity entity = containers.get(i);
					if (entity.getBoundingBox().intersects(box) && predicate.test(entity)) {
						out.add(entity);
					}
				}
			}
			entitiesSkipped += section.size() - seen;
			return Continuation.CONTINUE;
		});
		for (EnderDragonPart part : level.dragonParts()) {
			if (predicate.test(part) && part.getBoundingBox().intersects(box)) {
				out.add(part);
			}
		}
		return out;
	}

	public static long[] beginBench() {
		return new long[]{queries, entitiesSkipped};
	}

	public static String statsText(long[] start) {
		if (ServerTweaks.LITHIUM) {
			return "Funis (busca de carrinhos) -> feito pelo Lithium" + System.lineSeparator();
		}
		if (!isEnabled()) {
			return "Funis (busca de carrinhos) -> desligado" + System.lineSeparator();
		}
		return String.format(Locale.ROOT, "Funis (busca de carrinhos) -> %d buscas, %d entidades que não precisaram ser olhadas%n",
			queries - start[0], entitiesSkipped - start[1]);
	}
}
