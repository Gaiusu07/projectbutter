package com.butter.opt.server;

/** Added to every block entity: the ticker wrapper that ticks it, so it can sleep and wake. */
public interface SleepyBlockEntity {
	SleepingTicker butter$ticker();

	void butter$setTicker(SleepingTicker ticker);

	default void butter$sleep() {
		SleepingTicker ticker = butter$ticker();
		if (ticker != null && BlockEntitySleep.isEnabled() && !ticker.butter$isSleeping()) {
			ticker.butter$sleep();
			BlockEntitySleep.slept();
		}
	}

	default void butter$wake() {
		SleepingTicker ticker = butter$ticker();
		if (ticker != null) {
			ticker.butter$wake();
		}
	}
}
