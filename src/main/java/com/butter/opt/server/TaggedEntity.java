package com.butter.opt.server;

import net.minecraft.world.level.entity.EntityLookup;

/** Duck interface on {@code Entity} for {@link TagSelectorIndex}: the entity lookup it is in, and when it entered it. */
public interface TaggedEntity {
	EntityLookup<?> butter$lookup();

	void butter$setLookup(EntityLookup<?> lookup, long sequence);

	/** Order in which the entity entered its lookup, the order vanilla iterates (0 when in none). */
	long butter$lookupSequence();
}
