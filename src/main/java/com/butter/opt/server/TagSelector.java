package com.butter.opt.server;

/** Duck interface on {@code EntitySelector} and its parser: the first tag the selector requires, or null. */
public interface TagSelector {
	String butter$requiredTag();

	void butter$setRequiredTag(String tag);

	/** The entity type tag a {@code type=#...} option requires, or null. */
	net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<?>> butter$requiredTypeTag();

	void butter$setRequiredTypeTag(net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<?>> tag);
}
