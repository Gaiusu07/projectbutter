package com.butter.opt.visibility;

/**
 * Distinguishes the active camera pass so view-driven envelope culling is applied
 * only to {@link #MAIN_VIEW} without starving {@link #SHADOW_VIEW} shadow casters.
 */
public enum VisibilityContextMode {
	MAIN_VIEW,
	SHADOW_VIEW
}
