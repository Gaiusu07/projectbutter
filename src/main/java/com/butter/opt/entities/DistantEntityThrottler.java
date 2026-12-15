package com.butter.opt.entities;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.ShaderPipelineHints;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.metrics.ButterDiagnostics;
import com.butter.opt.modpack.ModCompatDetector;
import com.butter.opt.pacing.FramePacingBudget;
import com.butter.opt.visibility.ViewDrivenVisibilityEngine;
import com.butter.opt.visibility.VisibilityContextMode;
import com.butter.opt.visibility.VisibilityContextTracker;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * Throttles secondary rendering (shadows and idle animation cadence) and distant culling
 * for ground items and passive mobs (including off-gaze peripheral cadence reduction)
 * while keeping players, bosses, hostiles, hitboxes, and server logic intact.
 */
public final class DistantEntityThrottler {
	private static final DistantEntityThrottler INSTANCE = new DistantEntityThrottler();

	private long cachedFrameNumber = -1L;
	private boolean cachedCullEnabled = false;
	private boolean cachedThrottleEnabled = false;
	private double cachedCullDistSq = 128.0 * 128.0;
	private double cachedThrottleDistSq = 48.0 * 48.0;
	private int cachedThrottleInterval = 2;
	private boolean cachedCameraValid = false;
	private double cachedCamX = 0.0;
	private double cachedCamY = 0.0;
	private double cachedCamZ = 0.0;

	private DistantEntityThrottler() {
	}

	public static DistantEntityThrottler getInstance() {
		return INSTANCE;
	}

	private long refreshFrameStateIfNeeded() {
		long frame = FramePacingBudget.getInstance().getFrameNumber();
		if (frame == cachedFrameNumber) {
			return frame;
		}
		cachedFrameNumber = frame;
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled) {
			cachedCullEnabled = false;
			cachedThrottleEnabled = false;
			cachedCameraValid = false;
			return frame;
		}

		double effectiveCull = resolveEffectiveCullDistance(config);
		double throttleDist = resolveEffectiveThrottleDistance(config, effectiveCull);
		cachedCullDistSq = effectiveCull * effectiveCull;
		cachedThrottleDistSq = throttleDist * throttleDist;
		cachedThrottleInterval = Math.max(2, config.modpackEntities.entityThrottleInterval);
		cachedThrottleEnabled = config.modpackEntities.entityTickThrottling;

		Minecraft mc = Minecraft.getInstance();
		Camera cam = (mc != null && mc.gameRenderer != null) ? mc.gameRenderer.mainCamera() : null;
		Vec3 camPos = cam != null ? cam.position() : null;
		if (camPos != null) {
			cachedCamX = camPos.x;
			cachedCamY = camPos.y;
			cachedCamZ = camPos.z;
			cachedCameraValid = true;
		} else {
			cachedCameraValid = false;
		}

		boolean cullActive = config.modpackEntities.skipInvisibleEntityUpdates
			&& !ModCompatDetector.getInstance().shouldYieldEntityCulling();
		if (cullActive) {
			ShaderPipelineHints hints = ButterVulkanApi.getInstance().getActivePipelineHints();
			if (hints.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.ENTITY_CULLING)
				|| hints.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.SKIP_INVISIBLE_ENTITY_UPDATES)
				|| (VisibilityContextTracker.getMode() == VisibilityContextMode.SHADOW_VIEW && hints.requiresShadowPass())) {
				cullActive = false;
			}
		}
		cachedCullEnabled = cullActive;
		return frame;
	}

	/**
	 * Returns {@code true} if a distant ground item or passive mob exceeds the active cull
	 * distance and can be safely skipped during rendering.
	 */
	public boolean shouldCullEntity(Entity entity, double camX, double camY, double camZ) {
		if (entity == null || !isCullEligible(entity)) {
			return false;
		}
		if (!Double.isFinite(camX) || !Double.isFinite(camY) || !Double.isFinite(camZ)) {
			return false;
		}
		refreshFrameStateIfNeeded();
		if (!cachedCullEnabled) {
			return false;
		}

		double dx = entity.getX() - camX;
		double dy = entity.getY() - camY;
		double dz = entity.getZ() - camZ;
		if ((dx * dx + dy * dy + dz * dz) > cachedCullDistSq) {
			ButterDiagnostics.getInstance().recordThrottledEntity();
			com.butter.metrics.ModCostTracker.getInstance().increment(entity.getType(), com.butter.metrics.ModCostTracker.ENTITY_RENDER_CULLED);
			return true;
		}
		return false;
	}

	/**
	 * Reduces shadow-piece generation and secondary animation update frequency on distant
	 * or peripheral off-gaze ground items and passive mobs.
	 */
	public void applyDistantRenderThrottle(Entity entity, EntityRenderState state) {
		if (entity == null || state == null || !isThrottleEligible(entity)) {
			return;
		}
		long frame = refreshFrameStateIfNeeded();
		if (!cachedThrottleEnabled) {
			return;
		}

		boolean distant = state.distanceToCameraSq > cachedThrottleDistSq;
		boolean overBudget = FramePacingBudget.getInstance().isOverFrameBudget()
			&& state.distanceToCameraSq > (16.0 * 16.0);
		boolean offDirectGaze = false;
		double gazeThresholdSq = Math.max(12.0 * 12.0, cachedThrottleDistSq * 0.35);
		if (cachedCameraValid && state.distanceToCameraSq > gazeThresholdSq) {
			double alignment = ViewDrivenVisibilityEngine.getInstance().getHysteresis().alignmentScore(
				cachedCamX,
				cachedCamY,
				cachedCamZ,
				entity.getX(),
				entity.getY() + entity.getBbHeight() * 0.5,
				entity.getZ()
			);
			offDirectGaze = alignment < 0.35;
		}

		if (!distant && !offDirectGaze && !overBudget) {
			return;
		}

		int effectiveInterval = offDirectGaze ? cachedThrottleInterval * 2 : cachedThrottleInterval;
		boolean offCadence = ((frame + Math.abs(entity.getId())) % effectiveInterval) != 0L;
		boolean throttled = false;
		if (offCadence) {
			state.shadowRadius = 0.0f;
			state.shadowPieces.clear();
			throttled = true;
		} else if (state.shadowPieces.isEmpty()) {
			state.shadowRadius = 0.0f;
		}
		float flooredAge = (float) (Math.floor(state.ageInTicks / effectiveInterval) * effectiveInterval);
		if (flooredAge != state.ageInTicks) {
			state.ageInTicks = flooredAge;
			throttled = true;
		}
		if (throttled || overBudget) {
			ButterDiagnostics.getInstance().recordThrottledEntity();
			com.butter.metrics.ModCostTracker.getInstance().increment(entity.getType(), com.butter.metrics.ModCostTracker.ENTITY_THROTTLED);
		}
	}

	public double resolveEffectiveCullDistance(ButterConfig config) {
		if (config.modpackEntities.scaleEntityDistanceWithRenderDistance) {
			Minecraft mc = Minecraft.getInstance();
			if (mc != null && mc.options != null) {
				int renderChunks = Math.max(2, mc.options.renderDistance().get());
				double entityScale = Math.max(0.5, mc.options.entityDistanceScaling().get());
				double scaled = Math.max(32.0, renderChunks * 16.0 * 0.85 * entityScale);
				return Math.max(16.0, Math.min(config.modpackEntities.entityCullDistance, scaled));
			}
		}
		return Math.max(16.0, config.modpackEntities.entityCullDistance);
	}

	public double resolveEffectiveThrottleDistance(ButterConfig config, double effectiveCullDist) {
		if (config.modpackEntities.scaleEntityDistanceWithRenderDistance) {
			Minecraft mc = Minecraft.getInstance();
			if (mc != null && mc.options != null) {
				int renderChunks = Math.max(2, mc.options.renderDistance().get());
				double entityScale = Math.max(0.5, mc.options.entityDistanceScaling().get());
				double scaled = Math.max(12.0, Math.min(48.0, renderChunks * 16.0 * 0.35 * entityScale));
				return Math.max(12.0, Math.min(effectiveCullDist * 0.75, Math.min(config.modpackEntities.entityThrottleDistance, scaled)));
			}
		}
		return Math.max(12.0, config.modpackEntities.entityThrottleDistance);
	}

	private static boolean isProtectedEntity(Entity entity) {
		if (EntitySafety.isAlwaysKept(entity)) {
			return true;
		}
		if (entity instanceof Player
			|| entity instanceof TamableAnimal
			|| entity instanceof EnderDragon
			|| entity instanceof WitherBoss
			|| entity.isPassenger()
			|| entity.isVehicle()
			|| entity.hasCustomName()
			|| entity.isCurrentlyGlowing()
			|| entity.getBbWidth() > 2.5f
			|| entity.getBbHeight() > 2.5f) {
			return true;
		}
		return entity instanceof LivingEntity living && living.getMaxHealth() >= 100.0f;
	}

	private static boolean isCullEligible(Entity entity) {
		if (isProtectedEntity(entity)) {
			return false;
		}
		if (entity instanceof ItemEntity) {
			return true;
		}
		if (entity.getType() == null) {
			return false;
		}
		MobCategory category = entity.getType().getCategory();
		return category == MobCategory.CREATURE
			|| category == MobCategory.AMBIENT
			|| category == MobCategory.AXOLOTLS
			|| category == MobCategory.WATER_CREATURE
			|| category == MobCategory.WATER_AMBIENT
			|| category == MobCategory.UNDERGROUND_WATER_CREATURE;
	}

	private static boolean isThrottleEligible(Entity entity) {
		return !isProtectedEntity(entity);
	}
}
