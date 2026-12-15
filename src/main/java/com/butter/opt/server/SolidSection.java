package com.butter.opt.server;

import net.minecraft.world.entity.Entity;

import java.util.List;

/** Added to {@code EntitySection}: short lists of some of its entities, each null when empty. */
public interface SolidSection {
	/** The entities others can collide with ({@link SolidEntityIndex}). */
	List<Entity> butter$solids();

	/** The entities that are containers, such as chest minecarts ({@link ContainerEntityIndex}). */
	List<Entity> butter$containers();
}
