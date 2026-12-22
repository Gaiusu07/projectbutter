package com.butter.opt.entities;

import com.butter.opt.pacing.FramePacingBudget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.player.Player;

/**
 * Entities Butter never culls or leaves without ticks, whatever the distance or visibility: players, the
 * camera entity, whatever the crosshair is on, vehicles and their riders, glowing entities,
 * bosses (vanilla's and anything with 100+ max health), and every entity while hitboxes are
 * shown (F3+B), so what is drawn always matches what can be hit.
 */
public final class EntitySafety {
	private static long cachedFrame = Long.MIN_VALUE;
	private static boolean hitboxesShown;

	private EntitySafety() {
	}

	public static boolean isAlwaysKept(Entity entity) {
		if (entity == null) {
			return true;
		}
		if (entity instanceof Player
			|| entity instanceof EnderDragon
			|| entity instanceof WitherBoss
			|| entity.isVehicle()
			|| entity.isPassenger()
			|| entity.isCurrentlyGlowing()) {
			return true;
		}
		if (entity instanceof LivingEntity living && living.getMaxHealth() >= 100.0f) {
			return true;
		}
		Minecraft mc = Minecraft.getInstance();
		if (entity == mc.getCameraEntity() || entity == mc.crosshairPickEntity) {
			return true;
		}
		return hitboxesShown(mc);
	}

	private static boolean hitboxesShown(Minecraft mc) {
		long frame = FramePacingBudget.getInstance().getFrameNumber();
		if (frame != cachedFrame) {
			cachedFrame = frame;
			boolean shown = false;
			try {
				shown = mc.debugEntries != null && mc.debugEntries.isCurrentlyEnabled(DebugScreenEntries.ENTITY_HITBOXES);
			} catch (Throwable ignored) {
				shown = false;
			}
			hitboxesShown = shown;
		}
		return hitboxesShown;
	}
}
