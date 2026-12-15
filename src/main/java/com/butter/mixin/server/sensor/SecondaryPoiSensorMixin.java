package com.butter.mixin.server.sensor;

import com.butter.opt.server.SensorTweaks;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.SecondaryPoiSensor;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A profession with no secondary block never finds one: skip the 405-block scan, erase the memory like vanilla. */
@Mixin(SecondaryPoiSensor.class)
public abstract class SecondaryPoiSensorMixin {
	@Inject(method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/npc/villager/Villager;)V", at = @At("HEAD"), cancellable = true)
	private void butter$noSecondaryBlock(ServerLevel level, Villager villager, CallbackInfo ci) {
		if (SensorTweaks.isEnabled() && villager.getVillagerData().profession().value().secondaryPoi().isEmpty()) {
			SensorTweaks.jobScanSkipped();
			villager.getBrain().eraseMemory(MemoryModuleType.SECONDARY_JOB_SITE);
			ci.cancel();
		}
	}
}
