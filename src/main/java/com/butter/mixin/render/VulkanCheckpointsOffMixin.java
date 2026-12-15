package com.butter.mixin.render;

import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.device.GpuDebugOptions;
import com.mojang.renderpearl.backend.vulkan.VulkanBackend;
import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import net.fabricmc.loader.api.FabricLoader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * On NVIDIA and AMD the game turns on a GPU crash-diagnostics extension
 * ({@code VK_NV_device_diagnostic_checkpoints} or {@code VK_AMD_buffer_marker}) and writes a marker
 * at the start and end of every render pass, only so a crash report can say where the GPU died.
 * The extension costs driver work on every frame. Butter leaves it off, so the game uses its own
 * no-op checkpoints, unless validation layers are on. Polydium does the same, so this stays off
 * while Polydium is installed. Takes effect when the game starts.
 */
@Mixin(VulkanBackend.class)
public class VulkanCheckpointsOffMixin {
	@WrapOperation(method = "createDevice(Lcom/mojang/renderpearl/api/device/GpuDebugOptions;)Lcom/mojang/renderpearl/api/device/GpuDevice;",
		at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/backend/vulkan/VulkanFeatureSets;optionalFeatureSets()Ljava/util/Set;"))
	private Set<FeatureSet> butter$dropCheckpoints(Operation<Set<FeatureSet>> original, @Local(argsOnly = true) GpuDebugOptions debug) {
		Set<FeatureSet> sets = original.call();
		var config = ButterConfigManager.get();
		if (!config.general.modEnabled || !config.pacing.disableGpuCrashMarkers
			|| FabricLoader.getInstance().isModLoaded("polydium")
			|| (debug != null && debug.useValidationLayers())) {
			return sets;
		}
		Set<FeatureSet> kept = new LinkedHashSet<>(sets);
		boolean removed = kept.remove(VulkanFeatureSets.AMD_BUFFER_MARKER_FEATURESET);
		removed |= kept.remove(VulkanFeatureSets.NV_DIAGNOSTIC_CHECKPOINT_FEATURESET);
		if (removed) {
			ButterClientMod.LOGGER.info("[Butter] GPU crash markers (Vulkan checkpoints) left off.");
		}
		return kept;
	}
}
