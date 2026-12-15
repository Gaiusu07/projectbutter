package com.butter.opt.entities;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.mixin.entities.BoundTickingBlockEntityAccessor;
import com.butter.mixin.entities.RebindableTickerAccessor;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Block entities with a client ticker (chest lids, spawners, conduits, and in modpacks many machines animating or
 * spawning particles) tick every client tick, seen or not. A distant one outside the view (padded) ticks only once
 * every {@link #REFRESH_EVERY} ticks instead, so its state never falls far behind. Never skipped: anything within the
 * entity culling distance, while a container screen is open, block entities whose renderer draws beyond the block or
 * far away (beacon beams, end gateways, big modded models), campfires (their smoke is seen from afar), and namespaces
 * the user excluded from block entity culling. What changes from vanilla: such a block entity, when turned towards,
 * may show an animation that resumes from a slightly older state, and makes fewer of its own particles meanwhile.
 */
public final class ClientBlockEntityTickSkip {
	private static final double MARGIN = 3.0;
	private static final int REFRESH_EVERY = 20;

	/** Per type: true when it must always tick. Render thread only. */
	private static final Map<BlockEntityType<?>, Boolean> EXEMPT = new IdentityHashMap<>();
	private static long skipped;
	private static boolean failed;

	private ClientBlockEntityTickSkip() {
	}

	/** Render thread (client level tick). */
	public static boolean shouldSkip(TickingBlockEntity ticker, Level level) {
		if (failed) {
			return false;
		}
		try {
			ButterConfig config = ButterConfigManager.get();
			if (!config.general.modEnabled || !config.modpackEntities.offscreenBlockEntityTickSkip) {
				return false;
			}
			Minecraft mc = Minecraft.getInstance();
			if (mc.gameRenderer == null || mc.levelRenderer == null || mc.gui.screen() instanceof AbstractContainerScreen<?>) {
				return false;
			}
			Frustum frustum = BlockEntityCuller.getInstance().getLastMainFrustum();
			Camera camera = mc.gameRenderer.mainCamera();
			if (frustum == null || camera == null) {
				return false;
			}
			BlockPos pos = ticker.getPos();
			Vec3 cam = camera.position();
			double dx = pos.getX() + 0.5 - cam.x;
			double dy = pos.getY() + 0.5 - cam.y;
			double dz = pos.getZ() + 0.5 - cam.z;
			double min = config.modpackEntities.occlusionCullingMinDistance;
			if (dx * dx + dy * dy + dz * dz < min * min) {
				return false;
			}
			if (Math.floorMod(level.getGameTime() + pos.hashCode(), REFRESH_EVERY) == 0) {
				return false;
			}
			if (frustum.isVisible(new AABB(pos).inflate(MARGIN))) {
				return false;
			}
			BlockEntity be = blockEntityOf(ticker);
			if (be == null || isExempt(be, mc, config)) {
				return false;
			}
			skipped++;
			return true;
		} catch (Throwable t) {
			failed = true;
			ButterClientMod.LOGGER.warn("[Butter] Off-screen block entity tick skip disabled after an error.", t);
			return false;
		}
	}

	private static BlockEntity blockEntityOf(TickingBlockEntity ticker) {
		TickingBlockEntity t = ticker;
		if (t instanceof RebindableTickerAccessor wrapper) {
			t = wrapper.butter$getTicker();
		}
		return t instanceof BoundTickingBlockEntityAccessor bound ? bound.butter$getBlockEntity() : null;
	}

	private static boolean isExempt(BlockEntity be, Minecraft mc, ButterConfig config) {
		BlockEntityType<?> type = be.getType();
		Boolean known = EXEMPT.get(type);
		if (known != null) {
			return known;
		}
		boolean exempt = type == BlockEntityTypes.CAMPFIRE;
		if (!exempt) {
			BlockEntityRenderer<BlockEntity, ?> renderer = mc.levelRenderer.blockEntityRenderDispatcher().getRenderer(be);
			exempt = renderer != null && (renderer.shouldRenderOffScreen() || renderer.getViewDistance() >= 256);
		}
		if (!exempt) {
			Identifier id = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type);
			List<String> excluded = config.modpackEntities.excludedBlockEntityNamespaces;
			exempt = id == null || (excluded != null && excluded.contains(id.getNamespace()));
		}
		EXEMPT.put(type, exempt);
		return exempt;
	}

	/** Ticks skipped since the last call; clears the per-type cache too (world exit, resources may have changed). */
	public static long takeSkippedAndReset() {
		long n = skipped;
		skipped = 0L;
		EXEMPT.clear();
		return n;
	}
}
