package com.butter.opt.entities;

/** What {@link WallCuller} remembers about one entity or block entity. Render thread only. */
public final class WallCullState {
	boolean hidden;
	/** The camera and world the answer is for ({@link WallOcclusion#version}). */
	int version;
	int axis = -1;
	/** The box the answer is for. */
	double minX;
	double minY;
	double minZ;
	double maxX;
	double maxY;
	double maxZ;
	/** Visible ones are looked at again only from this time on. */
	long nextTestNanos;
	long waitNanos;

	/** Kept on the entity itself, so it goes away with it. */
	public interface Holder {
		WallCullState butter$wallCullState();

		void butter$setWallCullState(WallCullState state);
	}
}
