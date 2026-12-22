package com.butter.opt.entities;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.metrics.ModCostTracker;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Occlusion culling for entities, driven by vanilla's section occlusion graph.
 *
 * <p>The graph's breadth-first search reaches every section visible from the camera through
 * open faces, independently of the frustum (empty air sections included). An entity none of
 * whose sections were reached is hidden behind terrain. When far enough away:
 * <ul>
 *   <li>mobs, armor stands, dropped items and experience orbs skip {@code Entity.tick()} on the client —
 *       {@code commonTick()} still runs, so the old position, network interpolation and {@code tickCount}
 *       keep advancing and the entity is in the right place, without a jump, when it comes into view;</li>
 *   <li>those that show nothing outside their box ({@link WallCuller#showsOnlyInItsBox}) are not extracted for
 *       rendering.</li>
 * </ul>
 * Anything uncertain (graph not ready, section unknown) counts as visible.
 */
public final class EntityOcclusionCuller {
	private static final EntityOcclusionCuller INSTANCE = new EntityOcclusionCuller();
	/** Entities whose bounding box spans more sections than this are never culled. */
	private static final int MAX_SECTIONS_CHECKED = 8;
	/** Entities larger than this (blocks, any axis) are never culled: bosses, multipart mobs. */
	private static final double MAX_CULLABLE_SIZE = 6.0;
	/** Blocks added around an entity's box before the off-screen test. */
	private static final double OFFSCREEN_MARGIN = 3.0;

	private final AtomicLong tickCulled = new AtomicLong();
	private final AtomicLong renderCulled = new AtomicLong();
	private final AtomicBoolean fallbackTripped = new AtomicBoolean(false);
	private final BlockPos.MutableBlockPos scratchPos = new BlockPos.MutableBlockPos();

	private EntityOcclusionCuller() {
		ButterConfigManager.addListener(ignored -> fallbackTripped.set(false));
	}

	public static EntityOcclusionCuller getInstance() {
		return INSTANCE;
	}

	public long getTickCulledCount() {
		return tickCulled.get();
	}

	public long getRenderCulledCount() {
		return renderCulled.get();
	}

	private static boolean isEnabled(ButterConfig config) {
		return config.general.modEnabled && config.modpackEntities.occlusionEntityCulling;
	}

	/** Called from {@code ClientLevel.tickNonPassenger}: true when only {@code commonTick} should run. */
	public boolean shouldSkipTick(Entity entity) {
		if (canRest(entity) && (isCulled(entity) || isOffscreen(entity))) {
			tickCulled.incrementAndGet();
			ModCostTracker.count(entity.getType(), ModCostTracker.ENTITY_TICK_SKIPPED);
			return true;
		}
		return false;
	}

	/**
	 * What the others do in their tick is noticed without seeing them: the thunder and the flash of a lightning bolt, a
	 * rocket's launch. The same goes for blazes, heard from further away than resting starts. The bosses heard from afar
	 * (warden, ender dragon) are kept by {@link EntitySafety}.
	 */
	private static boolean canRest(Entity entity) {
		return entity instanceof LivingEntity && !(entity instanceof Blaze)
			|| entity instanceof ItemEntity
			|| entity instanceof ExperienceOrb;
	}

	/** Called after vanilla's {@code isEntityVisible} returned true: true when it must be hidden. */
	public boolean shouldSkipRender(Entity entity, float partialTick) {
		if (isCulled(entity) || WallCuller.getInstance().isHidden(entity, partialTick)) {
			renderCulled.incrementAndGet();
			ModCostTracker.count(entity.getType(), ModCostTracker.ENTITY_RENDER_CULLED);
			return true;
		}
		return false;
	}

	private boolean isCulled(Entity entity) {
		if (entity == null || fallbackTripped.get()) {
			return false;
		}
		try {
			ButterConfig config = ButterConfigManager.get();
			if (!isEnabled(config)) {
				return false;
			}
			Minecraft mc = Minecraft.getInstance();
			if (mc.levelRenderer == null || mc.gameRenderer == null || isExempt(entity, mc)) {
				return false;
			}
			Camera camera = mc.gameRenderer.mainCamera();
			if (camera == null) {
				return false;
			}
			Vec3 cam = camera.position();
			double minDist = config.modpackEntities.occlusionCullingMinDistance;
			if (entity.distanceToSqr(cam) < minDist * minDist) {
				return false;
			}
			return isOccluded(entity.getBoundingBox(), cam, mc.levelRenderer) && WallCuller.getInstance().showsOnlyInItsBox(entity);
		} catch (Throwable t) {
			if (fallbackTripped.compareAndSet(false, true)) {
				ButterClientMod.LOGGER.warn("[Butter] Entity occlusion culling disabled after an error.", t);
			}
			return false;
		}
	}

	/**
	 * Distant entity outside last frame's culling frustum (box grown by {@link #OFFSCREEN_MARGIN} so a
	 * turning camera finds it already ticking). It is not drawn either way; its tick (animation, idle
	 * particles) resumes when it comes back into view, with commonTick having kept it in place.
	 */
	private boolean isOffscreen(Entity entity) {
		if (entity == null || fallbackTripped.get()) {
			return false;
		}
		try {
			ButterConfig config = ButterConfigManager.get();
			if (!config.general.modEnabled || !config.modpackEntities.offscreenEntityTickSkip
				|| com.butter.opt.modpack.ModCompatDetector.getInstance().shouldYieldEntityCulling()) {
				return false;
			}
			Minecraft mc = Minecraft.getInstance();
			if (mc.gameRenderer == null || isExempt(entity, mc)) {
				return false;
			}
			net.minecraft.client.renderer.culling.Frustum frustum = BlockEntityCuller.getInstance().getLastMainFrustum();
			Camera camera = mc.gameRenderer.mainCamera();
			if (frustum == null || camera == null) {
				return false;
			}
			double minDist = config.modpackEntities.occlusionCullingMinDistance;
			if (entity.distanceToSqr(camera.position()) < minDist * minDist) {
				return false;
			}
			return !frustum.isVisible(entity.getBoundingBox().inflate(OFFSCREEN_MARGIN));
		} catch (Throwable t) {
			if (fallbackTripped.compareAndSet(false, true)) {
				ButterClientMod.LOGGER.warn("[Butter] Entity occlusion culling disabled after an error.", t);
			}
			return false;
		}
	}

	private static boolean isExempt(Entity entity, Minecraft mc) {
		if (EntitySafety.isAlwaysKept(entity)) {
			return true;
		}
		AABB box = entity.getBoundingBox();
		return box.getXsize() > MAX_CULLABLE_SIZE || box.getYsize() > MAX_CULLABLE_SIZE || box.getZsize() > MAX_CULLABLE_SIZE;
	}

	/** True only when the graph is ready and none of the sections the box touches were reached. */
	private boolean isOccluded(AABB box, Vec3 cam, LevelRenderer renderer) {
		SectionOcclusionGraph graph = renderer.sectionOcclusionGraph();
		ViewArea viewArea = renderer.viewArea();
		if (viewArea == null) {
			return false;
		}
		if (graph == null) {
			return false;
		}
		// Graph not (re)built yet, e.g. right after a teleport: the camera's own section is unknown.
		SectionRenderDispatcher.RenderSection camSection = viewArea.getRenderSectionAt(
			scratchPos.set(Mth.floor(cam.x), Mth.floor(cam.y), Mth.floor(cam.z))
		);
		if (camSection == null || graph.getNode(camSection) == null) {
			return false;
		}

		int minX = SectionPos.blockToSectionCoord(Mth.floor(box.minX - 0.5));
		int minY = SectionPos.blockToSectionCoord(Mth.floor(box.minY - 0.5));
		int minZ = SectionPos.blockToSectionCoord(Mth.floor(box.minZ - 0.5));
		int maxX = SectionPos.blockToSectionCoord(Mth.floor(box.maxX + 0.5));
		int maxY = SectionPos.blockToSectionCoord(Mth.floor(box.maxY + 0.5));
		int maxZ = SectionPos.blockToSectionCoord(Mth.floor(box.maxZ + 0.5));
		if ((maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1) > MAX_SECTIONS_CHECKED) {
			return false;
		}
		com.butter.opt.visibility.SurfaceCaveCuller caves = com.butter.opt.visibility.SurfaceCaveCuller.getInstance();
		for (int sx = minX; sx <= maxX; sx++) {
			for (int sy = minY; sy <= maxY; sy++) {
				for (int sz = minZ; sz <= maxZ; sz++) {
					SectionRenderDispatcher.RenderSection section = viewArea.getRenderSectionAt(
						scratchPos.set(SectionPos.sectionToBlockCoord(sx), SectionPos.sectionToBlockCoord(sy), SectionPos.sectionToBlockCoord(sz))
					);
					if (section == null || (graph.getNode(section) != null && !caves.wasCulled(section.getSectionNode()))) {
						// Unknown (outside the view area / build height) or reached by the graph.
						return false;
					}
				}
			}
		}
		return true;
	}
}
