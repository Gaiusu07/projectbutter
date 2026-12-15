package com.butter.mixin;

import com.butter.metrics.ButterMetrics;
import com.butter.metrics.FramePhase;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.device.GpuSurface;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.sounds.MusicManager;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.network.PacketProcessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.function.BooleanSupplier;

/**
 * Times the top-level phases of a client frame ({@code runTick} / {@code renderFrame}) while a
 * benchmark runs, so frametime spikes can be attributed. Outside a benchmark each wrapper costs
 * one volatile read.
 */
@Mixin(value = Minecraft.class, priority = 500)
public class MinecraftFramePhaseMixin {
	@WrapOperation(
		method = "runTick",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/network/PacketProcessor;processQueuedPackets()V"),
		require = 0
	)
	private void butter$timePackets(PacketProcessor processor, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(processor);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.PACKETS, t);
		}
	}

	@WrapOperation(
		method = "runTick",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;runAllTasks()V"),
		require = 0
	)
	private void butter$timeTasks(Minecraft self, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(self);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.TASKS, t);
		}
	}

	@WrapOperation(
		method = "runTick",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;tick()V"),
		require = 0
	)
	private void butter$timeTick(Minecraft self, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(self);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.TICK, t);
		}
	}

	@WrapOperation(
		method = "renderFrame",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;extract(Lnet/minecraft/client/DeltaTracker;Z)V"),
		require = 0
	)
	private void butter$timeExtract(GameRenderer renderer, DeltaTracker deltaTracker, boolean renderLevel, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(renderer, deltaTracker, renderLevel);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.EXTRACT, t);
		}
	}

	@WrapOperation(
		method = "renderFrame",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;render()V"),
		require = 0
	)
	private void butter$timeRender(GameRenderer renderer, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(renderer);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.RENDER, t);
		}
	}

	@WrapOperation(
		method = "renderFrame",
		at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/device/GpuSurface;acquireNextTexture()V"),
		require = 0
	)
	private void butter$timeAcquire(GpuSurface surface, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(surface);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.ACQUIRE, t);
		}
	}

	@WrapOperation(
		method = "renderFrame",
		at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/device/GpuSurface;present()V"),
		require = 0
	)
	private void butter$timePresent(GpuSurface surface, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(surface);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.PRESENT, t);
		}
	}

	@WrapOperation(
		method = "renderFrame",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/FramerateLimiter;limitDisplayFPS(I)V"),
		require = 0
	)
	private void butter$timeFpsLimit(int limit, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(limit);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.FPS_LIMIT, t);
		}
	}

	// ---- Sub-phases of Minecraft.tick() ----

	@WrapOperation(
		method = "tick",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;tick()V"),
		require = 0
	)
	private void butter$timeGameRendererTick(GameRenderer renderer, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(renderer);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.TICK_GAME_RENDERER, t);
		}
	}

	@WrapOperation(
		method = "tick",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Gui;tick()V"),
		require = 0
	)
	private void butter$timeGuiTick(Gui gui, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(gui);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.TICK_GUI, t);
		}
	}

	@WrapOperation(
		method = "tick",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;tickEntities()V"),
		require = 0
	)
	private void butter$timeEntityTick(ClientLevel level, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(level);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.TICK_ENTITIES, t);
		}
	}

	@WrapOperation(
		method = "tick",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;tickBlockEntities()V"),
		require = 0
	)
	private void butter$timeBlockEntityTick(ClientLevel level, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(level);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.TICK_BLOCK_ENTITIES, t);
		}
	}

	@WrapOperation(
		method = "tick",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/sounds/MusicManager;tick()V"),
		require = 0
	)
	private void butter$timeMusicTick(MusicManager music, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(music);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.TICK_SOUND, t);
		}
	}

	@WrapOperation(
		method = "tick",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/sounds/SoundManager;tick(Z)V"),
		require = 0
	)
	private void butter$timeSoundTick(SoundManager sound, boolean paused, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(sound, paused);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.TICK_SOUND, t);
		}
	}

	@WrapOperation(
		method = "tick",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;tick(Ljava/util/function/BooleanSupplier;)V"),
		require = 0
	)
	private void butter$timeLevelTick(ClientLevel level, BooleanSupplier haveTime, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(level, haveTime);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.TICK_LEVEL, t);
		}
	}

	@WrapOperation(
		method = "tick",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;animateTick(III)V"),
		require = 0
	)
	private void butter$timeAnimateTick(ClientLevel level, int x, int y, int z, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(level, x, y, z);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.TICK_ANIMATE, t);
		}
	}

	@WrapOperation(
		method = "tick",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/particle/ParticleEngine;tick()V"),
		require = 0
	)
	private void butter$timeParticleTick(ParticleEngine particles, Operation<Void> original) {
		long t = ButterMetrics.getInstance().phaseStart();
		try {
			original.call(particles);
		} finally {
			ButterMetrics.getInstance().phaseEnd(FramePhase.TICK_PARTICLES, t);
		}
	}
}
