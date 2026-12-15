package com.butter.mixin;

import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Leaves out Butter's integrated-server mixins ({@code com.butter.mixin.server}) when Lithium is
 * installed: Lithium does the same work on the same methods, and two redirects of one call would
 * clash. Everything else is applied as listed.
 */
public class ButterMixinPlugin implements IMixinConfigPlugin {
	private static final String SERVER_PACKAGE = "com.butter.mixin.server.";

	private boolean lithium;

	@Override
	public void onLoad(String mixinPackage) {
		this.lithium = FabricLoader.getInstance().isModLoaded("lithium");
	}

	@Override
	public String getRefMapperConfig() {
		return null;
	}

	@Override
	public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		return !(this.lithium && mixinClassName.startsWith(SERVER_PACKAGE));
	}

	@Override
	public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
	}

	@Override
	public List<String> getMixins() {
		return null;
	}

	@Override
	public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}

	@Override
	public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}
}
