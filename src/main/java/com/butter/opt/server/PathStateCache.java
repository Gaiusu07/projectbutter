package com.butter.opt.server;

/** Duck interface on {@code BlockBehaviour.BlockStateBase}: the state's cached path type ({@link PathTweaks}). */
public interface PathStateCache {
	PathTweaks.Info butter$pathInfo();

	void butter$setPathInfo(PathTweaks.Info info);
}
