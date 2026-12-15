package com.butter.opt.translucency;

/**
 * Classification of translucent geometry inside a compiled 16x16x16 section,
 * determining whether dynamic camera-distance sorting is ever required.
 */
public enum TranslucentSortType {
	/** No translucent quads present in the section. */
	NONE,
	/** All translucent quads lie on axis-aligned plane(s); order only flips when crossing midpoint planes. */
	STATIC_NORMAL_RELATIVE,
	/** Mixed angles or complex overlapping translucent layers requiring camera-distance sorting. */
	DYNAMIC
}
