package com.butter.opt.server;

import java.util.Set;
import net.minecraft.world.entity.Entity;

/** Duck interface on {@code EntityLookup} for {@link TagSelectorIndex}: its entities grouped by scoreboard tag. */
public interface TagIndexedLookup {
	/** Entities of this lookup that carry {@code tag}, or null when none does. Not a copy. */
	Set<Entity> butter$tagged(String tag);

	/** Entities of this lookup of {@code type}, or null when none. Not a copy. */
	Set<Entity> butter$ofType(net.minecraft.world.entity.EntityType<?> type);

	/** Entities carrying {@code tag}, in the order vanilla iterates them; cached until the group changes. Do not modify. */
	Entity[] butter$taggedOrdered(String tag);

	/** Entities of {@code type}, in the order vanilla iterates them; cached until the group changes. Do not modify. */
	Entity[] butter$ofTypeOrdered(net.minecraft.world.entity.EntityType<?> type);

	void butter$tagAdded(Entity entity, String tag);

	void butter$tagRemoved(Entity entity, String tag);
}
