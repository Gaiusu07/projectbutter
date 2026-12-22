package com.butter.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Typed client configuration model for all Butter subsystems.
 */
public class ButterConfig {
	public GeneralSettings general = new GeneralSettings();
	public VulkanChunkSettings vulkanChunk = new VulkanChunkSettings();
	public VisibilitySettings visibility = new VisibilitySettings();
	public ModpackEntitiesSettings modpackEntities = new ModpackEntitiesSettings();
	public PacingSettings pacing = new PacingSettings();
	public ServerSettings server = new ServerSettings();
	public QualitySettings quality = new QualitySettings();
	public LearningSettings learning = new LearningSettings();

	public static ButterConfig createDefault() {
		ButterConfig config = new ButterConfig();
		config.applyProfile(ButterProfile.BALANCED);
		config.sanitize();
		return config;
	}

	/**
	 * Creates a deep copy of this configuration so UI edits can be discarded or applied atomically.
	 */
	public ButterConfig copy() {
		ButterConfig copy = new ButterConfig();
		copy.general = this.general.copy();
		copy.vulkanChunk = this.vulkanChunk.copy();
		copy.visibility = this.visibility.copy();
		copy.modpackEntities = this.modpackEntities.copy();
		copy.pacing = this.pacing.copy();
		copy.server = this.server.copy();
		copy.quality = this.quality.copy();
		copy.learning = this.learning.copy();
		copy.sanitize();
		return copy;
	}

	/**
	 * Ensures no nested section is null and clamps all numeric parameters to safe bounds.
	 */
	/** A fresh random token for the Butter MCP bridge (128 bits, hex). */
	public void sanitize() {
		if (general == null) {
			general = new GeneralSettings();
		}
		// No longer offered in the menu: Butter is always on and always replaces the Video Settings button.
		general.modEnabled = true;
		general.replaceVideoSettingsButton = true;
		if (general.profile == null) {
			general.profile = ButterProfile.BALANCED;
		}
		if (general.fpsHudMode == null) {
			general.fpsHudMode = FpsHudMode.SIMPLE;
		}
		if (general.fpsHudPosition == null) {
			general.fpsHudPosition = FpsHudPosition.TOP_LEFT;
		}
		if (vulkanChunk == null) {
			vulkanChunk = new VulkanChunkSettings();
		}
		if (visibility == null) {
			visibility = new VisibilitySettings();
		}
		if (modpackEntities == null) {
			modpackEntities = new ModpackEntitiesSettings();
		}
		if (pacing == null) {
			pacing = new PacingSettings();
		}
		if (server == null) {
			server = new ServerSettings();
		}
		if (quality == null) {
			quality = new QualitySettings();
		}
		if (learning == null) {
			learning = new LearningSettings();
		}
		if (learning.aggressiveness == null) {
			learning.aggressiveness = LearningAggressiveness.MEDIUM;
		}

		vulkanChunk.maxChunkBuildsPerFrame = clampInt(vulkanChunk.maxChunkBuildsPerFrame, 1, 16);
		vulkanChunk.lodStartChunks = clampInt(vulkanChunk.lodStartChunks, 6, 64);
		vulkanChunk.maxChunkUploadsPerFrame = clampInt(vulkanChunk.maxChunkUploadsPerFrame, 1, 16);
		vulkanChunk.translucencySortThreshold = clampDouble(vulkanChunk.translucencySortThreshold, 0.1, 4.0);

		visibility.belowCameraRangeBlocks = clampInt(visibility.belowCameraRangeBlocks, 0, 128);
		visibility.aboveCameraRangeBlocks = clampInt(visibility.aboveCameraRangeBlocks, 0, 128);
		visibility.belowFeetVisibilityRadius = clampInt(visibility.belowFeetVisibilityRadius, 4, 32);
		visibility.caveCullingMargin = clampInt(visibility.caveCullingMargin, 0, 32);
		visibility.leafCullingMode = clampInt(visibility.leafCullingMode, 0, 2);
		vulkanChunk.meshCacheDiskMb = clampInt(vulkanChunk.meshCacheDiskMb, 64, 8192);
		quality.hudHeavyElementRefreshHz = clampInt(quality.hudHeavyElementRefreshHz, 10, 120);
		quality.hudHeavyElementThresholdMicros = clampInt(quality.hudHeavyElementThresholdMicros, 20, 5000);
		if (quality.hudThrottleExcludedMods == null) {
			quality.hudThrottleExcludedMods = "";
		}
		visibility.hysteresisSensitivity = clampDouble(visibility.hysteresisSensitivity, 0.05, 1.00);

		modpackEntities.blockEntityRenderDistance = clampInt(modpackEntities.blockEntityRenderDistance, 16, 256);
		modpackEntities.entityCullDistance = clampInt(modpackEntities.entityCullDistance, 16, 256);
		modpackEntities.entityThrottleDistance = clampInt(modpackEntities.entityThrottleDistance, 12, 128);
		modpackEntities.entityThrottleInterval = clampInt(modpackEntities.entityThrottleInterval, 2, 8);
		modpackEntities.occlusionCullingMinDistance = clampInt(modpackEntities.occlusionCullingMinDistance, 8, 128);
		modpackEntities.visualRebuildDebounceTicks = clampInt(modpackEntities.visualRebuildDebounceTicks, 1, 10);
		if (modpackEntities.excludedBlockEntityNamespaces == null) {
			modpackEntities.excludedBlockEntityNamespaces = new ArrayList<>();
		} else {
			List<String> normalized = new ArrayList<>(modpackEntities.excludedBlockEntityNamespaces.size());
			for (String ns : modpackEntities.excludedBlockEntityNamespaces) {
				if (ns != null) {
					String trimmed = ns.trim().toLowerCase(Locale.ROOT);
					if (!trimmed.isEmpty() && !normalized.contains(trimmed)) {
						normalized.add(trimmed);
					}
				}
			}
			modpackEntities.excludedBlockEntityNamespaces = normalized;
		}

		pacing.targetFrameTimeMs = clampDouble(pacing.targetFrameTimeMs, 4.0, 33.3);
		pacing.chunkBudgetPercent = clampInt(pacing.chunkBudgetPercent, 10, 70);
		pacing.maxMeshUploadMsPerFrame = clampDouble(pacing.maxMeshUploadMsPerFrame, 2.0, 16.0);

		quality.animatedTextureDistance = clampInt(quality.animatedTextureDistance, 8, 128);
		quality.offscreenAnimationDivisor = clampInt(quality.offscreenAnimationDivisor, 0, 16);
		quality.terrainFogMultiplier = clampDouble(quality.terrainFogMultiplier, 0.25, 3.0);
		quality.underwaterFogMultiplier = clampDouble(quality.underwaterFogMultiplier, 0.25, 3.0);
		quality.weatherParticleDensity = clampDouble(quality.weatherParticleDensity, 0.0, 1.0);
		quality.zoomFovMultiplier = clampDouble(quality.zoomFovMultiplier, 0.10, 0.60);
		quality.zoomSmoothness = clampDouble(quality.zoomSmoothness, 0.05, 1.00);

		learning.learningRate = clampDouble(learning.learningRate, 0.01, 0.50);
		learning.adaptationWindowSeconds = clampInt(learning.adaptationWindowSeconds, 3, 60);
	}

	/**
	 * Applies one of the built-in quick profiles ("Conservador", "Balanceado", "Agressivo").
	 */
	public void applyProfile(ButterProfile profile) {
		sanitize();
		if (profile == null || profile == ButterProfile.CUSTOM) {
			general.profile = ButterProfile.CUSTOM;
			return;
		}

		general.modEnabled = true;
		general.profile = profile;

		switch (profile) {
			case CONSERVATIVE -> {
				vulkanChunk.vulkanPipelineEnabled = true;
				vulkanChunk.optimizeChunkMeshUploads = true;
				vulkanChunk.vulkanAsyncStaging = false;
				vulkanChunk.compactVertexLayout = true;
				vulkanChunk.compactTerrainVertexFormat = true;
				vulkanChunk.compactTerrainMesher = true;
				vulkanChunk.omitOccludedConnectedFaces = true;
				vulkanChunk.regionMultiDrawBatching = true;
				vulkanChunk.fastPrimitiveCubeMesher = true;
				vulkanChunk.asyncTranslucencySort = true;
				vulkanChunk.translucencySortThreshold = 0.3;
				vulkanChunk.maxChunkBuildsPerFrame = 6;
				vulkanChunk.maxChunkUploadsPerFrame = 6;
				vulkanChunk.prioritizeNearChunks = true;
				vulkanChunk.deferDistantChunkMeshing = false;

				visibility.viewDrivenTraversal = true;
				visibility.bitwiseVisibilityGraph = true;
				visibility.belowCameraRangeBlocks = 24;
				visibility.aboveCameraRangeBlocks = 64;
				visibility.belowFeetMeshGenerationCut = false;
				visibility.belowFeetVisibilityRadius = 20;
				visibility.openingPortalExpansion = true;
				visibility.dynamicFrustumHysteresis = false;
				visibility.hysteresisSensitivity = 0.20;

				modpackEntities.modpackAutoCompat = true;
				modpackEntities.debounceMachineVisualRebuilds = true;
				modpackEntities.visualRebuildDebounceTicks = 2;
				modpackEntities.internImmutableModelData = true;
				modpackEntities.cacheSectionBiomeLightBlend = true;
				modpackEntities.blockEntityDistanceCulling = true;
				modpackEntities.blockEntityRenderDistance = 96;
				modpackEntities.entityTickThrottling = false;
				modpackEntities.scaleEntityDistanceWithRenderDistance = true;
				modpackEntities.entityThrottleDistance = 48;
				modpackEntities.entityThrottleInterval = 2;
				modpackEntities.entityCullDistance = 96;
				modpackEntities.skipInvisibleEntityUpdates = false;

				pacing.adaptiveFramePacing = true;
				pacing.targetFrameTimeMs = 16.6;
				pacing.smoothFrametimeSpikes = true;
				pacing.deferCosmeticParticlesOverBudget = false;
				pacing.chunkBudgetPercent = 45;
				pacing.maxMeshUploadMsPerFrame = 6.0;

				quality.smartTextureAnimationCulling = true;
				quality.animatedTextureDistance = 80;
				quality.offscreenAnimationDivisor = 2;
				quality.terrainFogMultiplier = 1.0;
				quality.underwaterFogMultiplier = 1.0;
				quality.weatherParticleDensity = 1.0;
				quality.renderClouds = true;
				quality.renderVignette = true;
				quality.smoothZoomEnabled = true;
				quality.zoomFovMultiplier = 0.25;
				quality.zoomSmoothness = 0.25;
				quality.zoomReduceMouseSensitivity = true;

				learning.adaptiveLearningEnabled = false;
				learning.aggressiveness = LearningAggressiveness.LOW;
				learning.learningRate = 0.10;
				learning.adaptationWindowSeconds = 15;
				learning.persistLearnedWeights = true;
			}
			case BALANCED -> {
				vulkanChunk.vulkanPipelineEnabled = true;
				vulkanChunk.optimizeChunkMeshUploads = true;
				vulkanChunk.vulkanAsyncStaging = true;
				vulkanChunk.compactVertexLayout = true;
				vulkanChunk.compactTerrainVertexFormat = true;
				vulkanChunk.compactTerrainMesher = true;
				vulkanChunk.omitOccludedConnectedFaces = true;
				vulkanChunk.regionMultiDrawBatching = true;
				vulkanChunk.fastPrimitiveCubeMesher = true;
				vulkanChunk.asyncTranslucencySort = true;
				vulkanChunk.translucencySortThreshold = 0.5;
				vulkanChunk.maxChunkBuildsPerFrame = 4;
				vulkanChunk.maxChunkUploadsPerFrame = 4;
				vulkanChunk.prioritizeNearChunks = true;
				vulkanChunk.deferDistantChunkMeshing = true;

				visibility.viewDrivenTraversal = true;
				visibility.bitwiseVisibilityGraph = true;
				visibility.belowCameraRangeBlocks = 12;
				visibility.aboveCameraRangeBlocks = 48;
				visibility.belowFeetMeshGenerationCut = true;
				visibility.belowFeetVisibilityRadius = 12;
				visibility.openingPortalExpansion = true;
				visibility.dynamicFrustumHysteresis = true;
				visibility.hysteresisSensitivity = 0.35;

				modpackEntities.modpackAutoCompat = true;
				modpackEntities.debounceMachineVisualRebuilds = true;
				modpackEntities.visualRebuildDebounceTicks = 3;
				modpackEntities.internImmutableModelData = true;
				modpackEntities.cacheSectionBiomeLightBlend = true;
				modpackEntities.blockEntityDistanceCulling = true;
				modpackEntities.blockEntityRenderDistance = 64;
				modpackEntities.entityTickThrottling = true;
				modpackEntities.scaleEntityDistanceWithRenderDistance = true;
				modpackEntities.entityThrottleDistance = 32;
				modpackEntities.entityThrottleInterval = 3;
				modpackEntities.entityCullDistance = 72;
				modpackEntities.skipInvisibleEntityUpdates = true;

				pacing.adaptiveFramePacing = true;
				pacing.targetFrameTimeMs = 16.6;
				pacing.smoothFrametimeSpikes = true;
				pacing.deferCosmeticParticlesOverBudget = true;
				pacing.chunkBudgetPercent = 35;
				pacing.maxMeshUploadMsPerFrame = 4.0;

				quality.smartTextureAnimationCulling = true;
				quality.animatedTextureDistance = 48;
				quality.offscreenAnimationDivisor = 6;
				quality.terrainFogMultiplier = 1.0;
				quality.underwaterFogMultiplier = 1.0;
				quality.weatherParticleDensity = 1.0;
				quality.renderClouds = true;
				quality.renderVignette = true;
				quality.smoothZoomEnabled = true;
				quality.zoomFovMultiplier = 0.25;
				quality.zoomSmoothness = 0.25;
				quality.zoomReduceMouseSensitivity = true;

				learning.adaptiveLearningEnabled = true;
				learning.aggressiveness = LearningAggressiveness.MEDIUM;
				learning.learningRate = 0.15;
				learning.adaptationWindowSeconds = 10;
				learning.persistLearnedWeights = true;
			}
			case AGGRESSIVE -> {
				vulkanChunk.vulkanPipelineEnabled = true;
				vulkanChunk.optimizeChunkMeshUploads = true;
				vulkanChunk.vulkanAsyncStaging = true;
				vulkanChunk.compactVertexLayout = true;
				vulkanChunk.compactTerrainVertexFormat = true;
				vulkanChunk.compactTerrainMesher = true;
				vulkanChunk.omitOccludedConnectedFaces = true;
				vulkanChunk.regionMultiDrawBatching = true;
				vulkanChunk.fastPrimitiveCubeMesher = true;
				vulkanChunk.asyncTranslucencySort = true;
				vulkanChunk.translucencySortThreshold = 1.0;
				vulkanChunk.maxChunkBuildsPerFrame = 2;
				vulkanChunk.maxChunkUploadsPerFrame = 2;
				vulkanChunk.prioritizeNearChunks = true;
				vulkanChunk.deferDistantChunkMeshing = true;

				visibility.viewDrivenTraversal = true;
				visibility.bitwiseVisibilityGraph = true;
				visibility.belowCameraRangeBlocks = 4;
				visibility.aboveCameraRangeBlocks = 32;
				visibility.belowFeetMeshGenerationCut = true;
				visibility.belowFeetVisibilityRadius = 8;
				visibility.openingPortalExpansion = true;
				visibility.dynamicFrustumHysteresis = true;
				visibility.hysteresisSensitivity = 0.65;

				modpackEntities.modpackAutoCompat = true;
				modpackEntities.debounceMachineVisualRebuilds = true;
				modpackEntities.visualRebuildDebounceTicks = 4;
				modpackEntities.internImmutableModelData = true;
				modpackEntities.cacheSectionBiomeLightBlend = true;
				modpackEntities.blockEntityDistanceCulling = true;
				modpackEntities.blockEntityRenderDistance = 40;
				modpackEntities.entityTickThrottling = true;
				modpackEntities.scaleEntityDistanceWithRenderDistance = true;
				modpackEntities.entityThrottleDistance = 20;
				modpackEntities.entityThrottleInterval = 4;
				modpackEntities.entityCullDistance = 48;
				modpackEntities.skipInvisibleEntityUpdates = true;

				pacing.adaptiveFramePacing = true;
				pacing.targetFrameTimeMs = 8.3;
				pacing.smoothFrametimeSpikes = true;
				pacing.deferCosmeticParticlesOverBudget = true;
				pacing.chunkBudgetPercent = 25;
				pacing.maxMeshUploadMsPerFrame = 2.5;

				quality.smartTextureAnimationCulling = true;
				quality.animatedTextureDistance = 24;
				quality.offscreenAnimationDivisor = 0;
				quality.terrainFogMultiplier = 1.0;
				quality.underwaterFogMultiplier = 1.0;
				quality.weatherParticleDensity = 0.5;
				quality.renderClouds = true;
				quality.renderVignette = true;
				quality.smoothZoomEnabled = true;
				quality.zoomFovMultiplier = 0.25;
				quality.zoomSmoothness = 0.25;
				quality.zoomReduceMouseSensitivity = true;

				learning.adaptiveLearningEnabled = true;
				learning.aggressiveness = LearningAggressiveness.HIGH;
				learning.learningRate = 0.25;
				learning.adaptationWindowSeconds = 6;
				learning.persistLearnedWeights = true;
			}
			case CUSTOM -> {
			}
		}
		applyProfileCommon(profile);
		sanitize();
	}

	/**
	 * Options added after the three profiles were written. What draws or simulates exactly like
	 * vanilla is on everywhere; what can hide something for a moment (occlusion, cave and fog culling)
	 * or skips work (HUD throttle) is off in Conservative; Aggressive pushes the distances further.
	 * fastRandomTicks is left as the user set it: it conflicts with some mods.
	 */
	private void applyProfileCommon(ButterProfile profile) {
		boolean safe = profile == ButterProfile.CONSERVATIVE;
		boolean aggressive = profile == ButterProfile.AGGRESSIVE;

		vulkanChunk.opaqueTranslucentToSolid = true;
		vulkanChunk.leanMeshCulling = true;
		vulkanChunk.frapiButterLighting = true;
		vulkanChunk.distantChunkLod = !safe;
		vulkanChunk.lodStartChunks = aggressive ? 16 : 24;

		visibility.directionalFaceCulling = true;
		visibility.leafCullingMode = safe ? 0 : (aggressive ? 2 : 1);
		vulkanChunk.meshCache = !safe;
		vulkanChunk.reuseBlockCopies = !safe;
		visibility.surfaceCaveCulling = !safe;
		visibility.caveCullingMargin = aggressive ? 1 : 2;
		visibility.hiZOcclusionCulling = !safe;
		visibility.fogSectionCulling = !safe;
		visibility.shadowPassFaceCulling = aggressive;

		modpackEntities.directVertexWrites = true;
		modpackEntities.mergedItemSideFaces = true;
		modpackEntities.optimizedEntityShadows = true;
		modpackEntities.throttleFailedDisplayEntities = true;
		modpackEntities.occlusionEntityCulling = !safe;
		modpackEntities.wallCulling = !safe;
		modpackEntities.fastParticles = !safe;
		modpackEntities.offscreenEntityTickSkip = !safe;
		modpackEntities.offscreenBlockEntityTickSkip = !safe;
		modpackEntities.occlusionCullingMinDistance = aggressive ? 16 : 24;

		pacing.spreadNetworkPackets = true;
		pacing.pipelineWarmup = true;
		pacing.vulkanPipelineDiskCache = true;
		pacing.adaptiveVsync = true;
		pacing.skipRedundantVulkanState = true;
		pacing.disableGpuCrashMarkers = true;

		quality.hudThrottleHeavyElements = !safe;
		quality.hudHeavyElementRefreshHz = aggressive ? 20 : 30;
		quality.hudHeavyElementThresholdMicros = aggressive ? 60 : 100;
		quality.prewarmEntityModels = true;

		server.skipChunkSectionLocks = true;
		server.skipIdleNavigationChecks = true;
		server.skipUselessVillagerPoiScans = true;
		server.fastEntityTickList = true;
		server.sleepIdleBlockEntities = true;
		server.indexSolidEntities = true;
		server.fastBlockCollisions = true;
		server.fastHopperEntityLookup = true;
		server.sleepIdleHoppers = true;
		server.fastMobBrains = true;
		server.fastPathfinding = true;
		server.fastPoiSearch = true;
		server.fastSensors = true;
		server.fastMobGoals = true;
		server.fastItemMerging = true;
		server.fastExplosions = true;
		server.fastFluids = true;
		server.fastMobSpawning = true;
	}

	private static int clampInt(int value, int min, int max) {
		return Math.max(min, Math.min(max, value));
	}

	private static double clampDouble(double value, double min, double max) {
		if (Double.isNaN(value) || Double.isInfinite(value)) {
			return min;
		}
		return Math.max(min, Math.min(max, value));
	}

	public static class GeneralSettings {
		public boolean modEnabled = true;
		public boolean avoidDuplicateModWork = true;
		public boolean lowOverheadMode = false;
		public ButterProfile profile = ButterProfile.BALANCED;
		public boolean debugLogging = false;
		public boolean replaceVideoSettingsButton = true;
		public FpsHudMode fpsHudMode = FpsHudMode.SIMPLE;
		public FpsHudPosition fpsHudPosition = FpsHudPosition.TOP_LEFT;
		public boolean uiDarkMode = true;
		/** Undo a settings change when the game measurably runs worse after it ({@link SettingsRegressionGuard}). */
		public boolean autoRollbackOnRegression = true;
		/** Each repeated log message pattern is limited to 20 lines a minute. */
		public boolean limitLogSpam = true;
		/** Clear vanilla's leftover references to the old world after leaving it. */
		public boolean releaseOldWorld = true;
		/** The light engine shares unchanged parts of its section map between copies (decided when a world loads). */
		public boolean sharedLightMaps = true;
		/** During /butter bench, sample allocations with JFR and write per-mod / per-location totals next to the report. */
		public boolean benchAllocationProfiling = false;
		/** Measure memory allocations while playing and report them when leaving the world. */
		public boolean worldAllocationReport = false;
		/** Diagnostics for development: stack sampling, per-entity timing and world-exit reports in the log. Off by default. */
		public boolean diagnostics = false;

		public GeneralSettings copy() {
			GeneralSettings copy = new GeneralSettings();
			copy.modEnabled = this.modEnabled;
			copy.avoidDuplicateModWork = this.avoidDuplicateModWork;
			copy.lowOverheadMode = this.lowOverheadMode;
			copy.profile = this.profile;
			copy.debugLogging = this.debugLogging;
			copy.replaceVideoSettingsButton = this.replaceVideoSettingsButton;
			copy.fpsHudMode = this.fpsHudMode;
			copy.fpsHudPosition = this.fpsHudPosition;
			copy.uiDarkMode = this.uiDarkMode;
			copy.autoRollbackOnRegression = this.autoRollbackOnRegression;
			copy.limitLogSpam = this.limitLogSpam;
			copy.releaseOldWorld = this.releaseOldWorld;
			copy.sharedLightMaps = this.sharedLightMaps;
			copy.benchAllocationProfiling = this.benchAllocationProfiling;
			copy.worldAllocationReport = this.worldAllocationReport;
			copy.diagnostics = this.diagnostics;
			return copy;
		}
	}

	public static class VulkanChunkSettings {
		public boolean vulkanPipelineEnabled = true;
		public boolean optimizeChunkMeshUploads = true;
		public boolean vulkanAsyncStaging = true;
		public boolean compactVertexLayout = true;
		public boolean compactTerrainVertexFormat = true;
		public boolean compactTerrainMesher = true;
		/** force_translucent faces over fully opaque pixels bake into the solid layer. */
		public boolean opaqueTranslucentToSolid = true;
		/** Skip fluid surfaces under sealed ceilings and seam faces between identical stacked panes/bars. */
		public boolean leanMeshCulling = true;
		public boolean omitOccludedConnectedFaces = true;
		public boolean regionMultiDrawBatching = true;
		public boolean fastPrimitiveCubeMesher = true;
		/** Light and cull plain cube faces of mod (FRAPI) blocks with Butter instead of Indigo. */
		public boolean frapiButterLighting = true;
		public boolean asyncTranslucencySort = true;
		/** Copy an unchanged region's terrain draw commands from the previous frame instead of building them again. */
		public boolean regionCommandCache = true;
		/** Helper threads build the terrain draw list along with the render thread. */
		public boolean threadedDrawList = true;
		/** New regions start at a size learned from regions at the same height, and grow slower past the typical size. */
		public boolean learnedRegionSizes = true;
		public double translucencySortThreshold = 0.5;
		public int maxChunkBuildsPerFrame = 4;
		public int maxChunkUploadsPerFrame = 4;
		public boolean prioritizeNearChunks = true;
		public boolean deferDistantChunkMeshing = true;
		/** Mesh sections at least lodStartChunks away as 2x1x2 cells, without plants (distant detail level). */
		public boolean distantChunkLod = true;
		public int lodStartChunks = 24;
		/** Keep finished section meshes in memory and reuse them when nothing they were built from changed. */
		public boolean meshCache = true;
		/** Builds share one copy of a section's blocks until a block changes; visibility searches reuse their sets. */
		public boolean reuseBlockCopies = true;
		/** Also keep them on disk, in butter-mesh-cache, for the next time the world is joined. */
		public boolean meshCacheDisk = true;
		public int meshCacheDiskMb = 512;

		public VulkanChunkSettings copy() {
			VulkanChunkSettings copy = new VulkanChunkSettings();
			copy.vulkanPipelineEnabled = this.vulkanPipelineEnabled;
			copy.optimizeChunkMeshUploads = this.optimizeChunkMeshUploads;
			copy.vulkanAsyncStaging = this.vulkanAsyncStaging;
			copy.compactVertexLayout = this.compactVertexLayout;
			copy.compactTerrainVertexFormat = this.compactTerrainVertexFormat;
			copy.compactTerrainMesher = this.compactTerrainMesher;
			copy.opaqueTranslucentToSolid = this.opaqueTranslucentToSolid;
			copy.leanMeshCulling = this.leanMeshCulling;
			copy.omitOccludedConnectedFaces = this.omitOccludedConnectedFaces;
			copy.regionMultiDrawBatching = this.regionMultiDrawBatching;
			copy.fastPrimitiveCubeMesher = this.fastPrimitiveCubeMesher;
			copy.frapiButterLighting = this.frapiButterLighting;
			copy.asyncTranslucencySort = this.asyncTranslucencySort;
			copy.regionCommandCache = this.regionCommandCache;
			copy.threadedDrawList = this.threadedDrawList;
			copy.learnedRegionSizes = this.learnedRegionSizes;
			copy.translucencySortThreshold = this.translucencySortThreshold;
			copy.maxChunkBuildsPerFrame = this.maxChunkBuildsPerFrame;
			copy.maxChunkUploadsPerFrame = this.maxChunkUploadsPerFrame;
			copy.prioritizeNearChunks = this.prioritizeNearChunks;
			copy.deferDistantChunkMeshing = this.deferDistantChunkMeshing;
			copy.distantChunkLod = this.distantChunkLod;
			copy.lodStartChunks = this.lodStartChunks;
			copy.meshCache = this.meshCache;
			copy.reuseBlockCopies = this.reuseBlockCopies;
			copy.meshCacheDisk = this.meshCacheDisk;
			copy.meshCacheDiskMb = this.meshCacheDiskMb;
			return copy;
		}
	}

	public static class VisibilitySettings {
		public boolean viewDrivenTraversal = true;
		public boolean bitwiseVisibilityGraph = true;
		public int belowCameraRangeBlocks = 12;
		public int aboveCameraRangeBlocks = 48;
		public boolean belowFeetMeshGenerationCut = true;
		public int belowFeetVisibilityRadius = 12;
		/** Outdoors, hide sections buried below the surface of their neighbourhood (caves, ores, tunnels). */
		public boolean surfaceCaveCulling = true;
		public int caveCullingMargin = 2;
		/** Build nearby sections that are out of view (caves) while nothing visible needs building. */
		public boolean prebuildHiddenSections = true;
		/** Skip groups of terrain faces that point away from the camera (Sodium-style). */
		public boolean directionalFaceCulling = true;
		/** Skip terrain sections hidden behind terrain, using the previous frames' depth (Hi-Z). */
		public boolean hiZOcclusionCulling = true;
		/** Test sections on the GPU against the depth of the frame being drawn, in two passes; else on the CPU. */
		public boolean gpuOcclusionCulling = true;
		/** Hi-Z trades render thread time for GPU time: run it only while the GPU limits the frame rate. */
		public boolean hiZOnlyWhenGpuLimited = true;
		/** Skip sections the environmental fog fully covers when nothing behind them differs from the fog color. */
		public boolean fogSectionCulling = true;
		/** Do not draw faces between two adjacent leaf blocks (fancy leaves keep their cutout look). */
		/** Faces between two leaf blocks: 0 = all drawn (vanilla), 1 = smart (hidden only two leaves deep), 2 = fast (all hidden). */
		public int leafCullingMode = 1;
		/** Let an external shader's shadow pass ask Butter to skip faces turned away (off: every face is drawn). */
		public boolean shadowPassFaceCulling = false;
		public boolean openingPortalExpansion = true;
		public boolean dynamicFrustumHysteresis = true;
		/** Box visibility uses JOML testAab (same answer, fewer operations). */
		public boolean fastFrustumBoxTest = true;
		public double hysteresisSensitivity = 0.35;

		public VisibilitySettings copy() {
			VisibilitySettings copy = new VisibilitySettings();
			copy.viewDrivenTraversal = this.viewDrivenTraversal;
			copy.bitwiseVisibilityGraph = this.bitwiseVisibilityGraph;
			copy.belowCameraRangeBlocks = this.belowCameraRangeBlocks;
			copy.aboveCameraRangeBlocks = this.aboveCameraRangeBlocks;
			copy.belowFeetMeshGenerationCut = this.belowFeetMeshGenerationCut;
			copy.belowFeetVisibilityRadius = this.belowFeetVisibilityRadius;
			copy.surfaceCaveCulling = this.surfaceCaveCulling;
			copy.caveCullingMargin = this.caveCullingMargin;
			copy.prebuildHiddenSections = this.prebuildHiddenSections;
			copy.directionalFaceCulling = this.directionalFaceCulling;
			copy.hiZOcclusionCulling = this.hiZOcclusionCulling;
			copy.gpuOcclusionCulling = this.gpuOcclusionCulling;
			copy.hiZOnlyWhenGpuLimited = this.hiZOnlyWhenGpuLimited;
			copy.fogSectionCulling = this.fogSectionCulling;
			copy.leafCullingMode = this.leafCullingMode;
			copy.shadowPassFaceCulling = this.shadowPassFaceCulling;
			copy.openingPortalExpansion = this.openingPortalExpansion;
			copy.dynamicFrustumHysteresis = this.dynamicFrustumHysteresis;
			copy.fastFrustumBoxTest = this.fastFrustumBoxTest;
			copy.hysteresisSensitivity = this.hysteresisSensitivity;
			return copy;
		}
	}

	public static class ModpackEntitiesSettings {
		public boolean modpackAutoCompat = true;
		/** Write entity model cubes, text glyphs and particles straight into vertex buffers (Sodium-style). */
		public boolean directVertexWrites = true;
		/** Bake the side faces of generated item models as merged strips instead of one quad per edge pixel. */
		public boolean mergedItemSideFaces = true;
		/** Entity shadows: shared per-position block/light lookups and direct buffer writes. */
		public boolean optimizedEntityShadows = true;
		/** Spawners: do not retry a display entity that failed to load every frame. */
		public boolean throttleFailedDisplayEntities = true;
		public boolean debounceMachineVisualRebuilds = true;
		public int visualRebuildDebounceTicks = 3;
		public boolean internImmutableModelData = true;
		public boolean cacheSectionBiomeLightBlend = true;
		public List<String> excludedBlockEntityNamespaces = new ArrayList<>();
		public boolean blockEntityDistanceCulling = true;
		public int blockEntityRenderDistance = 64;
		public boolean entityTickThrottling = true;
		public boolean scaleEntityDistanceWithRenderDistance = true;
		public int entityThrottleDistance = 32;
		public int entityThrottleInterval = 3;
		public int entityCullDistance = 72;
		public boolean skipInvisibleEntityUpdates = true;
		/** Skip the client tick and rendering of distant entities hidden behind terrain (occlusion graph). */
		public boolean occlusionEntityCulling = true;
		/** Do not draw entities and block entities with solid blocks between them and the camera. */
		public boolean wallCulling = true;
		/** Particles: light kept while it holds, no collision search in open air, drawn as one record each. */
		public boolean fastParticles = true;
		public int occlusionCullingMinDistance = 24;
		/** Distant entities outside the camera view skip their client tick (commonTick still runs). */
		public boolean offscreenEntityTickSkip = true;
		/** Distant block entities outside the camera view tick on the client only once every 20 ticks. */
		public boolean offscreenBlockEntityTickSkip = true;

		public ModpackEntitiesSettings copy() {
			ModpackEntitiesSettings copy = new ModpackEntitiesSettings();
			copy.modpackAutoCompat = this.modpackAutoCompat;
			copy.directVertexWrites = this.directVertexWrites;
			copy.mergedItemSideFaces = this.mergedItemSideFaces;
			copy.optimizedEntityShadows = this.optimizedEntityShadows;
			copy.throttleFailedDisplayEntities = this.throttleFailedDisplayEntities;
			copy.debounceMachineVisualRebuilds = this.debounceMachineVisualRebuilds;
			copy.visualRebuildDebounceTicks = this.visualRebuildDebounceTicks;
			copy.internImmutableModelData = this.internImmutableModelData;
			copy.cacheSectionBiomeLightBlend = this.cacheSectionBiomeLightBlend;
			copy.excludedBlockEntityNamespaces = this.excludedBlockEntityNamespaces != null
				? new ArrayList<>(this.excludedBlockEntityNamespaces)
				: new ArrayList<>();
			copy.blockEntityDistanceCulling = this.blockEntityDistanceCulling;
			copy.blockEntityRenderDistance = this.blockEntityRenderDistance;
			copy.entityTickThrottling = this.entityTickThrottling;
			copy.scaleEntityDistanceWithRenderDistance = this.scaleEntityDistanceWithRenderDistance;
			copy.entityThrottleDistance = this.entityThrottleDistance;
			copy.entityThrottleInterval = this.entityThrottleInterval;
			copy.entityCullDistance = this.entityCullDistance;
			copy.skipInvisibleEntityUpdates = this.skipInvisibleEntityUpdates;
			copy.occlusionEntityCulling = this.occlusionEntityCulling;
			copy.wallCulling = this.wallCulling;
			copy.fastParticles = this.fastParticles;
			copy.occlusionCullingMinDistance = this.occlusionCullingMinDistance;
			copy.offscreenEntityTickSkip = this.offscreenEntityTickSkip;
			copy.offscreenBlockEntityTickSkip = this.offscreenBlockEntityTickSkip;
			return copy;
		}
	}

	public static class PacingSettings {
		public boolean adaptiveFramePacing = true;
		public double targetFrameTimeMs = 16.6;
		public boolean smoothFrametimeSpikes = true;
		public boolean deferCosmeticParticlesOverBudget = true;
		/** Handle received packets under a per-frame time budget instead of all in one frame. */
		public boolean spreadNetworkPackets = true;
		/** Compile, in the background, pipelines that earlier sessions compiled on first use. */
		public boolean pipelineWarmup = true;
		/** Keep a VkPipelineCache on disk between sessions (skipped when Polydium does it). */
		public boolean vulkanPipelineDiskCache = true;
		/** With VSync on, use FIFO_RELAXED when the driver offers it. */
		public boolean adaptiveVsync = true;
		/** Start each frame just in time for the GPU, and with VSync on hold frames under the refresh rate. */
		public boolean lowLatency = false;
		/** Short sounds out of hearing range, or duplicated while the channel pool is busy, take no channel. */
		public boolean soundChannelGuard = true;
		/** Copy the client's light maps for mesh builders at most once per tick. */
		public boolean clientLightCopyThrottle = true;
		/** Queued chunk light work is spread over frames by time instead of all at once. */
		public boolean clientLightUpdateBudget = true;
		/** Atlas sprites are written straight into the atlas instead of through one temporary GPU texture each. */
		public boolean directAtlasUpload = true;
		/** Skip Vulkan pipeline, uniform and buffer binds that repeat the bound state (skipped when Polydium does it). */
		public boolean skipRedundantVulkanState = true;
		/** Leave the GPU crash-diagnostics checkpoint extension off (skipped when Polydium does it). */
		public boolean disableGpuCrashMarkers = true;
		public int chunkBudgetPercent = 35;
		public double maxMeshUploadMsPerFrame = 4.0;

		public PacingSettings copy() {
			PacingSettings copy = new PacingSettings();
			copy.adaptiveFramePacing = this.adaptiveFramePacing;
			copy.targetFrameTimeMs = this.targetFrameTimeMs;
			copy.smoothFrametimeSpikes = this.smoothFrametimeSpikes;
			copy.deferCosmeticParticlesOverBudget = this.deferCosmeticParticlesOverBudget;
			copy.spreadNetworkPackets = this.spreadNetworkPackets;
			copy.pipelineWarmup = this.pipelineWarmup;
			copy.vulkanPipelineDiskCache = this.vulkanPipelineDiskCache;
			copy.adaptiveVsync = this.adaptiveVsync;
			copy.lowLatency = this.lowLatency;
			copy.soundChannelGuard = this.soundChannelGuard;
			copy.clientLightCopyThrottle = this.clientLightCopyThrottle;
			copy.clientLightUpdateBudget = this.clientLightUpdateBudget;
			copy.directAtlasUpload = this.directAtlasUpload;
			copy.skipRedundantVulkanState = this.skipRedundantVulkanState;
			copy.disableGpuCrashMarkers = this.disableGpuCrashMarkers;
			copy.chunkBudgetPercent = this.chunkBudgetPercent;
			copy.maxMeshUploadMsPerFrame = this.maxMeshUploadMsPerFrame;
			return copy;
		}
	}

	/** Integrated (singleplayer) server optimizations; all skipped when Lithium is installed. */
	public static class ServerSettings {
		/** Skip the debug locks on chunk-section reads and writes (decided when the first chunk is touched). */
		public boolean skipChunkSectionLocks = true;
		/** On block updates, check only mobs whose navigation holds a path. */
		public boolean skipIdleNavigationChecks = true;
		/** Skip the secondary work-block scan for villagers whose profession has none. */
		public boolean skipUselessVillagerPoiScans = true;
		/** Clone the entity tick map instead of copying it entry by entry. */
		public boolean fastEntityTickList = true;
		/** Let idle furnaces, brewing stands, campfires, chests and shulker boxes skip their tick until something changes. */
		public boolean sleepIdleBlockEntities = true;
		/** Collision queries check only the entities others can collide with (boats, shulkers, ...). */
		public boolean indexSolidEntities = true;
		/** Resting entities skip the block sweep; out-of-reach shapes skip the shape intersection. */
		public boolean fastBlockCollisions = true;
		/** Hoppers look for container entities only among the container entities of each section. */
		public boolean fastHopperEntityLookup = true;
		/** Empty hoppers with nothing to pull skip their search until something near them changes. */
		public boolean sleepIdleHoppers = true;
		public boolean fastMobBrains = true;
		public boolean fastPathfinding = true;
		public boolean fastPoiSearch = true;
		public boolean fastSensors = true;
		public boolean fastMobGoals = true;
		public boolean fastRandomTicks = false;
		public boolean fastItemMerging = true;
		public boolean fastExplosions = true;
		public boolean fastFluids = true;
		/** Tagged entity selectors (@e[tag=...]) test only the entities with that tag. */
		public boolean tagSelectorIndex = true;
		/** Reuse the temporary array vanilla allocates each time a chunk section is saved or repacked. */
		public boolean reusePaletteBuffers = true;
		public boolean fastMobSpawning = true;

		public ServerSettings copy() {
			ServerSettings copy = new ServerSettings();
			copy.skipChunkSectionLocks = this.skipChunkSectionLocks;
			copy.skipIdleNavigationChecks = this.skipIdleNavigationChecks;
			copy.skipUselessVillagerPoiScans = this.skipUselessVillagerPoiScans;
			copy.fastEntityTickList = this.fastEntityTickList;
			copy.sleepIdleBlockEntities = this.sleepIdleBlockEntities;
			copy.indexSolidEntities = this.indexSolidEntities;
			copy.fastBlockCollisions = this.fastBlockCollisions;
			copy.fastHopperEntityLookup = this.fastHopperEntityLookup;
			copy.sleepIdleHoppers = this.sleepIdleHoppers;
			copy.fastMobBrains = this.fastMobBrains;
			copy.fastPathfinding = this.fastPathfinding;
			copy.fastPoiSearch = this.fastPoiSearch;
			copy.fastSensors = this.fastSensors;
			copy.fastMobGoals = this.fastMobGoals;
			copy.fastRandomTicks = this.fastRandomTicks;
			copy.fastItemMerging = this.fastItemMerging;
			copy.fastExplosions = this.fastExplosions;
			copy.fastFluids = this.fastFluids;
			copy.tagSelectorIndex = this.tagSelectorIndex;
			copy.reusePaletteBuffers = this.reusePaletteBuffers;
			copy.fastMobSpawning = this.fastMobSpawning;
			return copy;
		}
	}

	public static class QualitySettings {
		public boolean smartTextureAnimationCulling = true;
		public int animatedTextureDistance = 48;
		public int offscreenAnimationDivisor = 6;
		public double terrainFogMultiplier = 1.0;
		public double underwaterFogMultiplier = 1.0;
		public double weatherParticleDensity = 1.0;
		public boolean renderClouds = true;
		public boolean renderVignette = true;
		/** Word-wrapped text lines are kept and reused while the text, width and fonts stay the same. */
		public boolean textSplitCache = true;
		/** The hovered item's tooltip lines are reused for one game tick. */
		public boolean tooltipCache = true;
		public boolean smoothZoomEnabled = true;
		public double zoomFovMultiplier = 0.25;
		public double zoomSmoothness = 0.25;
		public boolean zoomReduceMouseSensitivity = true;
		/** Re-run expensive mod HUD elements at a lower rate and replay their last output in between. */
		public boolean hudThrottleHeavyElements = true;
		public int hudHeavyElementRefreshHz = 30;
		/** Average cost (microseconds) above which a mod HUD element counts as heavy. */
		public int hudHeavyElementThresholdMicros = 100;
		/** Build every entity type's model ahead of time (loading screen, then ~1 ms per frame) to avoid first-sight hitches. */
		public boolean prewarmEntityModels = true;
		/** Mod ids (namespaces) never throttled: minimaps draw their map texture outside the GUI state, so a replayed frame would miss it. */
		public String hudThrottleExcludedMods = "journeymap,xaerominimap,xaeroworldmap,voxelmap,ftbchunks,map_atlases,antiqueatlas,minimap";

		public QualitySettings copy() {
			QualitySettings copy = new QualitySettings();
			copy.smartTextureAnimationCulling = this.smartTextureAnimationCulling;
			copy.animatedTextureDistance = this.animatedTextureDistance;
			copy.offscreenAnimationDivisor = this.offscreenAnimationDivisor;
			copy.terrainFogMultiplier = this.terrainFogMultiplier;
			copy.underwaterFogMultiplier = this.underwaterFogMultiplier;
			copy.weatherParticleDensity = this.weatherParticleDensity;
			copy.renderClouds = this.renderClouds;
			copy.renderVignette = this.renderVignette;
			copy.textSplitCache = this.textSplitCache;
			copy.tooltipCache = this.tooltipCache;
			copy.smoothZoomEnabled = this.smoothZoomEnabled;
			copy.zoomFovMultiplier = this.zoomFovMultiplier;
			copy.zoomSmoothness = this.zoomSmoothness;
			copy.zoomReduceMouseSensitivity = this.zoomReduceMouseSensitivity;
			copy.hudThrottleHeavyElements = this.hudThrottleHeavyElements;
			copy.hudHeavyElementRefreshHz = this.hudHeavyElementRefreshHz;
			copy.hudHeavyElementThresholdMicros = this.hudHeavyElementThresholdMicros;
			copy.prewarmEntityModels = this.prewarmEntityModels;
			copy.hudThrottleExcludedMods = this.hudThrottleExcludedMods;
			return copy;
		}
	}

	public static class LearningSettings {
		public boolean adaptiveLearningEnabled = true;
		public LearningAggressiveness aggressiveness = LearningAggressiveness.MEDIUM;
		public double learningRate = 0.15;
		public int adaptationWindowSeconds = 10;
		public boolean persistLearnedWeights = true;

		public LearningSettings copy() {
			LearningSettings copy = new LearningSettings();
			copy.adaptiveLearningEnabled = this.adaptiveLearningEnabled;
			copy.aggressiveness = this.aggressiveness;
			copy.learningRate = this.learningRate;
			copy.adaptationWindowSeconds = this.adaptationWindowSeconds;
			copy.persistLearnedWeights = this.persistLearnedWeights;
			return copy;
		}
	}
}
