package com.butter.opt.entities;

import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;

import java.util.Locale;

/**
 * Immutable cached per-{@link BlockEntityType} bounding box extents relative to block origin
 * so frustum culling runs via primitive coordinates without allocating {@code AABB} per frame.
 */
public record BlockEntityCullBox(
	double minX,
	double minY,
	double minZ,
	double maxX,
	double maxY,
	double maxZ
) {
	public static final BlockEntityCullBox COMPACT = new BlockEntityCullBox(-0.5, -0.5, -0.5, 1.5, 1.5, 1.5);
	public static final BlockEntityCullBox EXPANDED = new BlockEntityCullBox(-1.5, -1.0, -1.5, 2.5, 2.5, 2.5);

	public static BlockEntityCullBox forBlockEntity(BlockEntity blockEntity, BlockEntityRenderer<?, ?> renderer) {
		return blockEntity == null ? COMPACT : forType(blockEntity.getType());
	}

	public static BlockEntityCullBox forType(BlockEntityType<?> type) {
		if (type == null) {
			return COMPACT;
		}
		Identifier key = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type);
		if (key != null) {
			if (!"minecraft".equals(key.getNamespace())) {
				return EXPANDED;
			}
			String path = key.getPath().toLowerCase(Locale.ROOT);
			if (path.contains("chest")
				|| path.contains("bed")
				|| path.contains("banner")
				|| path.contains("shulker")
				|| path.contains("piston")
				|| path.contains("bell")
				|| path.contains("shelf")) {
				return EXPANDED;
			}
		}
		return COMPACT;
	}
}
