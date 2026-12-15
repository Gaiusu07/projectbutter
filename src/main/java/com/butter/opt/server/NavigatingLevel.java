package com.butter.opt.server;

import net.minecraft.world.entity.ai.navigation.PathNavigation;

import java.util.Set;

/** Added to {@code ServerLevel}: the navigations in this level that currently hold a path. */
public interface NavigatingLevel {
	Set<PathNavigation> butter$activeNavigations();
}
