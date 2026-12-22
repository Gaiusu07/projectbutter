package com.butter.mixin.light;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.opt.light.ShardedColumnMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** {@link DataLayerStorageMapShardMixin} for the sky light engine's second map, the top section of each column. */
@Mixin(targets = "net.minecraft.world.level.lighting.SkyLightSectionStorage$SkyDataLayerStorageMap")
public abstract class SkyDataLayerStorageMapShardMixin {
	@ModifyVariable(method = "<init>", at = @At("HEAD"), argsOnly = true)
	private static Long2IntOpenHashMap butter$shareUnchangedColumns(Long2IntOpenHashMap topSections) {
		if (topSections.getClass() != Long2IntOpenHashMap.class) {
			return topSections;
		}
		ButterConfig config = ButterConfigManager.get();
		return config.general.modEnabled && config.general.sharedLightMaps ? ShardedColumnMap.of(topSections) : topSections;
	}
}
