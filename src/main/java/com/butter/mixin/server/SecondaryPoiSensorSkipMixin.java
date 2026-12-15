package com.butter.mixin.server;

import com.butter.opt.server.ServerTweaks;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.SecondaryPoiSensor;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Every 2 s each villager reads the 405 blocks around it looking for its profession's secondary
 * work blocks. Only the farmer has any (farmland), so for everyone else the scan always finds
 * nothing and ends by erasing the memory. As Lithium's {@code ai.sensor.secondary_poi}, Butter
 * erases it straight away when the profession has none.
 */
@Mixin(SecondaryPoiSensor.class)
public class SecondaryPoiSensorSkipMixin {
	@Inject(method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/npc/villager/Villager;)V",
		at = @At("HEAD"), cancellable = true)
	private void butter$skipEmpty(ServerLevel level, Villager villager, CallbackInfo ci) {
		if (ServerTweaks.skipUselessPoiScans()
			&& villager.getVillagerData().profession().value().secondaryPoi().isEmpty()) {
			villager.getBrain().eraseMemory(MemoryModuleType.SECONDARY_JOB_SITE);
			ServerTweaks.poiScanSkipped();
			ci.cancel();
		}
	}
}
