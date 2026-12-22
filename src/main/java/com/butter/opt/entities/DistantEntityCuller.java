package com.butter.opt.entities;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.ShaderPipelineHints;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.metrics.ButterDiagnostics;
import com.butter.metrics.ModCostTracker;
import com.butter.opt.modpack.ModCompatDetector;
import com.butter.opt.pacing.FramePacingBudget;
import com.butter.opt.visibility.VisibilityContextMode;
import com.butter.opt.visibility.VisibilityContextTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;

/**
 * Does not draw dropped items and passive mobs beyond a distance. Players, bosses, hostile, named, mounted, glowing and
 * large entities are always left to the game.
 */
public final class DistantEntityCuller {
	private static final DistantEntityCuller INSTANCE = new DistantEntityCuller();

	private long cachedFrameNumber = -1L;
	private boolean cachedEnabled = false;
	private double cachedCullDistSq = 128.0 * 128.0;

	private DistantEntityCuller() {
	}

	public static DistantEntityCuller getInstance() {
		return INSTANCE;
	}

	private void refreshFrameStateIfNeeded() {
		long frame = FramePacingBudget.getInstance().getFrameNumber();
		if (frame == cachedFrameNumber) {
			return;
		}
		cachedFrameNumber = frame;
		ButterConfig config = ButterConfigManager.get();
		boolean active = config.general.modEnabled
			&& config.modpackEntities.skipInvisibleEntityUpdates
			&& !ModCompatDetector.getInstance().shouldYieldEntityCulling();
		if (active) {
			ShaderPipelineHints hints = ButterVulkanApi.getInstance().getActivePipelineHints();
			active = !hints.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.ENTITY_CULLING)
				&& !hints.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.SKIP_INVISIBLE_ENTITY_UPDATES)
				&& !(VisibilityContextTracker.getMode() == VisibilityContextMode.SHADOW_VIEW && hints.requiresShadowPass());
		}
		cachedEnabled = active;
		if (active) {
			double distance = resolveDistance(config);
			cachedCullDistSq = distance * distance;
		}
	}

	/** Whether this entity is an item or passive mob too far away to be drawn. */
	public boolean shouldCullEntity(Entity entity, double camX, double camY, double camZ) {
		if (entity == null || !Double.isFinite(camX) || !Double.isFinite(camY) || !Double.isFinite(camZ)) {
			return false;
		}
		refreshFrameStateIfNeeded();
		if (!cachedEnabled) {
			return false;
		}
		double dx = entity.getX() - camX;
		double dy = entity.getY() - camY;
		double dz = entity.getZ() - camZ;
		if (dx * dx + dy * dy + dz * dz <= cachedCullDistSq || !isEligible(entity)) {
			return false;
		}
		ButterDiagnostics.getInstance().recordCulledDistantEntity();
		ModCostTracker.count(entity.getType(), ModCostTracker.ENTITY_RENDER_CULLED);
		return true;
	}

	/** The set distance, stretched when the player raised the game's Entity Distance above 100%. */
	private static double resolveDistance(ButterConfig config) {
		Minecraft mc = Minecraft.getInstance();
		double entityScale = Math.max(0.5, mc.options.entityDistanceScaling().get());
		double distance = config.modpackEntities.entityCullDistance * Math.max(1.0, entityScale);
		if (config.modpackEntities.scaleEntityDistanceWithRenderDistance) {
			int renderChunks = Math.max(2, mc.options.renderDistance().get());
			distance = Math.min(distance, Math.max(32.0, renderChunks * 16.0 * 0.85 * entityScale));
		}
		return Math.max(16.0, distance);
	}

	private static boolean isEligible(Entity entity) {
		if (EntitySafety.isAlwaysKept(entity)
			|| entity instanceof Player
			|| entity instanceof TamableAnimal
			|| entity instanceof EnderDragon
			|| entity instanceof WitherBoss
			|| entity.isPassenger()
			|| entity.isVehicle()
			|| entity.hasCustomName()
			|| entity.isCurrentlyGlowing()
			|| entity.getBbWidth() > 2.5f
			|| entity.getBbHeight() > 2.5f
			|| (entity instanceof LivingEntity living && living.getMaxHealth() >= 100.0f)) {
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
}
