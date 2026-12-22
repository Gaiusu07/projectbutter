package com.butter.mixin.light;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.opt.light.ShardedSectionMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * The light engine clones its map of every loaded section after each batch of light updates. Butter gives it a
 * map whose clone shares what did not change ({@link ShardedSectionMap}): same contents, published at the same
 * moment. Decided when a world creates its light engine; copies keep the kind of the map they come from.
 */
@Mixin(DataLayerStorageMap.class)
public abstract class DataLayerStorageMapShardMixin {
	@ModifyVariable(method = "<init>", at = @At("HEAD"), argsOnly = true)
	private static Long2ObjectOpenHashMap<DataLayer> butter$shareUnchangedSections(Long2ObjectOpenHashMap<DataLayer> map) {
		if (map.getClass() != Long2ObjectOpenHashMap.class) {
			return map;
		}
		ButterConfig config = ButterConfigManager.get();
		return config.general.modEnabled && config.general.sharedLightMaps ? ShardedSectionMap.of(map) : map;
	}
}
