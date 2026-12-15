package com.butter.opt.modpack;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import net.fabricmc.loader.api.FabricLoader;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Automatically detects competing/complementary performance mods via Fabric Loader
 * ({@code immediatelyfast}, {@code entityculling}, {@code sodium}, {@code vulkanmod},
 * {@code ferritecore}, {@code lithium}, {@code modernfix}, {@code c2me})
 * so Butter can yield overlapping work and avoid duplicate CPU/GPU overhead.
 */
public final class ModCompatDetector {
	private static final ModCompatDetector INSTANCE = new ModCompatDetector();

	private final boolean immediatelyFastLoaded;
	private final boolean entityCullingLoaded;
	private final boolean sodiumLoaded;
	private final boolean vulkanModLoaded;
	private final boolean ferriteCoreLoaded;
	private final boolean lithiumLoaded;
	private final boolean modernFixLoaded;
	private final boolean c2meLoaded;
	private final List<String> detectedModNames;
	private final String detectedSummary;

	private ModCompatDetector() {
		boolean ifLoaded = false;
		boolean ecLoaded = false;
		boolean sodLoaded = false;
		boolean vmLoaded = false;
		boolean fcLoaded = false;
		boolean liLoaded = false;
		boolean mfLoaded = false;
		boolean cmLoaded = false;
		List<String> names = new ArrayList<>(8);

		try {
			FabricLoader loader = FabricLoader.getInstance();
			ifLoaded = loader.isModLoaded("immediatelyfast");
			ecLoaded = loader.isModLoaded("entityculling") || loader.isModLoaded("entity_culling");
			sodLoaded = loader.isModLoaded("sodium");
			vmLoaded = loader.isModLoaded("vulkanmod");
			fcLoaded = loader.isModLoaded("ferritecore");
			liLoaded = loader.isModLoaded("lithium");
			mfLoaded = loader.isModLoaded("modernfix");
			cmLoaded = loader.isModLoaded("c2me");

			if (ifLoaded) {
				names.add("ImmediatelyFast");
			}
			if (ecLoaded) {
				names.add("EntityCulling");
			}
			if (sodLoaded) {
				names.add("Sodium");
			}
			if (vmLoaded) {
				names.add("VulkanMod");
			}
			if (fcLoaded) {
				names.add("FerriteCore");
			}
			if (liLoaded) {
				names.add("Lithium");
			}
			if (mfLoaded) {
				names.add("ModernFix");
			}
			if (cmLoaded) {
				names.add("C2ME");
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] ModCompatDetector check failed safely.", t);
		}

		this.immediatelyFastLoaded = ifLoaded;
		this.entityCullingLoaded = ecLoaded;
		this.sodiumLoaded = sodLoaded;
		this.vulkanModLoaded = vmLoaded;
		this.ferriteCoreLoaded = fcLoaded;
		this.lithiumLoaded = liLoaded;
		this.modernFixLoaded = mfLoaded;
		this.c2meLoaded = cmLoaded;
		this.detectedModNames = Collections.unmodifiableList(names);
		this.detectedSummary = names.isEmpty() ? "" : String.join(", ", names);
	}

	public static ModCompatDetector getInstance() {
		return INSTANCE;
	}

	public boolean isImmediatelyFastLoaded() {
		return immediatelyFastLoaded;
	}

	public boolean isEntityCullingLoaded() {
		return entityCullingLoaded;
	}

	public boolean isSodiumLoaded() {
		return sodiumLoaded;
	}

	public boolean isVulkanModLoaded() {
		return vulkanModLoaded;
	}

	public boolean isFerriteCoreLoaded() {
		return ferriteCoreLoaded;
	}

	public boolean isLithiumLoaded() {
		return lithiumLoaded;
	}

	public boolean isModernFixLoaded() {
		return modernFixLoaded;
	}

	public boolean isC2meLoaded() {
		return c2meLoaded;
	}

	public boolean hasDetectedMods() {
		return !detectedModNames.isEmpty();
	}

	public List<String> getDetectedModNames() {
		return detectedModNames;
	}

	public String getDetectedSummary() {
		return detectedSummary;
	}

	public boolean isDuplicateAvoidanceActive() {
		ButterConfig config = ButterConfigManager.get();
		return config.general.modEnabled && config.general.avoidDuplicateModWork;
	}

	public boolean shouldYieldEntityCulling() {
		return isDuplicateAvoidanceActive() && entityCullingLoaded;
	}

	public boolean shouldYieldBlockEntityFrustumCulling() {
		return isDuplicateAvoidanceActive() && entityCullingLoaded;
	}

	public boolean shouldYieldHudUiAndRedundantUploads() {
		return isDuplicateAvoidanceActive() && immediatelyFastLoaded;
	}

	public boolean shouldYieldTerrainRendererToExternal() {
		return isDuplicateAvoidanceActive() && (sodiumLoaded || vulkanModLoaded);
	}

	public String getTerrainYieldReason() {
		if (!shouldYieldTerrainRendererToExternal()) {
			return null;
		}
		if (sodiumLoaded && vulkanModLoaded) {
			return "Sodium+VulkanMod";
		}
		return sodiumLoaded ? "Sodium" : "VulkanMod";
	}

	public boolean shouldYieldStateInterning() {
		return isDuplicateAvoidanceActive() && ferriteCoreLoaded;
	}
}
