package com.butter.opt.server;

import com.butter.config.ButterConfigManager;
import com.butter.mixin.server.collision.ClientLevelEntitiesAccessor;
import com.butter.mixin.server.collision.PersistentSectionManagerAccessor;
import com.butter.mixin.server.collision.ServerLevelEntitiesAccessor;
import com.butter.mixin.server.collision.TransientSectionManagerAccessor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Continuation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragonPart;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * Faster entity collisions, after Lithium's {@code entity.collisions.intersection}.
 *
 * <p>Every time an entity moves, vanilla gathers every entity in the sections around it and asks each
 * whether it is solid to the mover ({@code canBeCollidedWith}). Only a few classes ever answer yes
 * (boats, shulkers and the happy ghast in vanilla), since {@code Entity}'s own answer is always no.
 * Butter keeps, in each entity section, a list of the entities whose class overrides that method
 * (vanilla or modded, found by reflection) and asks only those, with the same box test, the same
 * exclusion and the same predicate, so the result holds the same entities. A mover whose class
 * overrides {@code canCollideWith} (boats and minecarts also collide with mobs) takes vanilla's path.
 */
public final class SolidEntityIndex {
	private static final boolean NAMES_OK = methodExists("canBeCollidedWith") && methodExists("canCollideWith");

	private static final ClassValue<Boolean> SOLID = new ClassValue<>() {
		@Override
		protected Boolean computeValue(Class<?> type) {
			return overrides(type, "canBeCollidedWith");
		}
	};

	private static final ClassValue<Boolean> CUSTOM_COLLIDER = new ClassValue<>() {
		@Override
		protected Boolean computeValue(Class<?> type) {
			return overrides(type, "canCollideWith");
		}
	};

	private static long fastQueries;
	private static long vanillaQueries;

	private SolidEntityIndex() {
	}

	private static boolean methodExists(String name) {
		try {
			return Entity.class.getMethod(name, Entity.class).getDeclaringClass() == Entity.class;
		} catch (ReflectiveOperationException | RuntimeException e) {
			return false;
		}
	}

	/** True unless the class certainly inherits {@code Entity}'s own method; any doubt counts as an override. */
	private static boolean overrides(Class<?> type, String name) {
		if (!NAMES_OK) {
			return true;
		}
		try {
			return type.getMethod(name, Entity.class).getDeclaringClass() != Entity.class;
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			return true;
		}
	}

	/** Whether sections keep their solid list (always, unless Lithium does this or names cannot be read). */
	public static boolean isTracking() {
		return NAMES_OK && !ServerTweaks.LITHIUM;
	}

	public static boolean isSolid(Entity entity) {
		return SOLID.get(entity.getClass());
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.server.indexSolidEntities && isTracking();
	}

	static EntitySectionStorage<Entity> storageOf(Level level) {
		if (level instanceof ServerLevel server) {
			return ((PersistentSectionManagerAccessor) ((ServerLevelEntitiesAccessor) server).butter$entityManager()).butter$sectionStorage();
		}
		if (level instanceof ClientLevel client) {
			return ((TransientSectionManagerAccessor) ((ClientLevelEntitiesAccessor) client).butter$entityStorage()).butter$sectionStorage();
		}
		return null;
	}

	/**
	 * The entities vanilla's {@code getEntities(except, box, predicate)} would return for a collision
	 * query, or null when the query must go the vanilla way.
	 */
	public static List<Entity> collisionCandidates(Object getter, Entity except, AABB box, Predicate<? super Entity> predicate) {
		if (!(getter instanceof Level level) || !isEnabled() || (except != null && CUSTOM_COLLIDER.get(except.getClass()))) {
			vanillaQueries++;
			return null;
		}
		EntitySectionStorage<Entity> storage = storageOf(level);
		if (storage == null) {
			vanillaQueries++;
			return null;
		}
		fastQueries++;
		List<Entity> out = new ArrayList<>();
		storage.forEachAccessibleNonEmptySection(box, section -> {
			List<Entity> solids = ((SolidSection) section).butter$solids();
			if (solids != null) {
				for (int i = 0, n = solids.size(); i < n; i++) {
					Entity entity = solids.get(i);
					if (entity.getBoundingBox().intersects(box) && entity != except && predicate.test(entity)) {
						out.add(entity);
					}
				}
			}
			return Continuation.CONTINUE;
		});
		for (EnderDragonPart part : level.dragonParts()) {
			if (part != except && SOLID.get(part.getClass()) && predicate.test(part) && part.getBoundingBox().intersects(box)) {
				out.add(part);
			}
		}
		return out;
	}

	public static long[] beginBench() {
		return new long[]{fastQueries, vanillaQueries};
	}

	public static String statsText(long[] start) {
		if (ServerTweaks.LITHIUM) {
			return "Colisão entre entidades -> feito pelo Lithium" + System.lineSeparator();
		}
		if (!isEnabled()) {
			return NAMES_OK ? "Colisão entre entidades -> desligado" + System.lineSeparator()
				: "Colisão entre entidades -> indisponível (nomes de método não encontrados)" + System.lineSeparator();
		}
		long fast = fastQueries - start[0];
		long vanilla = vanillaQueries - start[1];
		return String.format(Locale.ROOT, "Colisão entre entidades -> %d buscas só nas entidades sólidas, %d pelo caminho vanilla (barcos, carrinhos e afins)%n",
			fast, vanilla);
	}
}
