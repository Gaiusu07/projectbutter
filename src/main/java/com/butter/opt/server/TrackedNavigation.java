package com.butter.opt.server;

/** Added to {@code PathNavigation}: forget that this navigation is in its level's active set. */
public interface TrackedNavigation {
	void butter$untrack();
}
