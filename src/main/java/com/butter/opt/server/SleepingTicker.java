package com.butter.opt.server;

/** Added to the chunk's block-entity ticker wrapper: while asleep its tick does nothing. */
public interface SleepingTicker {
	void butter$sleep();

	void butter$wake();

	boolean butter$isSleeping();
}
