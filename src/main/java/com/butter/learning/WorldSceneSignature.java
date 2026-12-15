package com.butter.learning;

import com.butter.opt.visibility.ViewDrivenVisibilityEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;

/**
 * Discrete, low-overhead classification of the current world/scene context used
 * as the state key for Butter's contextual reinforcement learner.
 */
public record WorldSceneSignature(
	String dimensionId,
	int regionX,
	int regionZ,
	OcclusionBucket occlusion,
	LoadBucket blockEntityLoad,
	LoadBucket particleDensity,
	CameraMotionBucket cameraMotion
) {
	public enum OcclusionBucket {
		CLOSED_INTERIOR("CLOSED"),
		SEMI_OPEN("SEMI"),
		OPEN_EXTERIOR("OPEN");

		private final String tag;

		OcclusionBucket(String tag) {
			this.tag = tag;
		}

		public String tag() {
			return tag;
		}
	}

	public enum LoadBucket {
		LOW("LOW"),
		MEDIUM("MED"),
		HIGH("HIGH");

		private final String tag;

		LoadBucket(String tag) {
			this.tag = tag;
		}

		public String tag() {
			return tag;
		}
	}

	public enum CameraMotionBucket {
		STATIC("STATIC"),
		MOVING("MOVING"),
		FAST_TURN("FAST_TURN");

		private final String tag;

		CameraMotionBucket(String tag) {
			this.tag = tag;
		}

		public String tag() {
			return tag;
		}
	}

	/**
	 * Captures the current scene signature on the client tick with minimal overhead.
	 */
	public static WorldSceneSignature capture(
		Minecraft client,
		double visibleBlockEntitiesPerFrame,
		double particlesPerSec,
		double cameraMoveBlocksPerSec
	) {
		if (client == null || client.level == null || client.player == null) {
			return new WorldSceneSignature(
				"minecraft:overworld",
				0,
				0,
				OcclusionBucket.SEMI_OPEN,
				LoadBucket.LOW,
				LoadBucket.LOW,
				CameraMotionBucket.STATIC
			);
		}

		ClientLevel level = client.level;
		String dimId = level.dimension().identifier().toString();

		int blockX = (int) Math.floor(client.player.getX());
		int blockY = (int) Math.floor(client.player.getEyeY());
		int blockZ = (int) Math.floor(client.player.getZ());

		// Group chunks into 8x8-chunk (128x128-block) spatial regions.
		int regX = SectionPos.blockToSectionCoord(blockX) >> 3;
		int regZ = SectionPos.blockToSectionCoord(blockZ) >> 3;

		OcclusionBucket occlusion = classifyOcclusion(level, blockX, blockY, blockZ);
		LoadBucket beBucket = classifyBlockEntityLoad(visibleBlockEntitiesPerFrame);
		LoadBucket particleBucket = classifyParticleDensity(particlesPerSec);
		CameraMotionBucket motionBucket = classifyCameraMotion(cameraMoveBlocksPerSec);

		return new WorldSceneSignature(dimId, regX, regZ, occlusion, beBucket, particleBucket, motionBucket);
	}

	private static OcclusionBucket classifyOcclusion(ClientLevel level, int x, int y, int z) {
		BlockPos eyePos = new BlockPos(x, y, z);
		boolean seesSky = level.canSeeSky(eyePos);

		ViewDrivenVisibilityEngine vis = ViewDrivenVisibilityEngine.getInstance();
		int accepted = vis.getLastAcceptedCount();
		int candidates = vis.getLastCandidateCount();

		if (seesSky && (candidates <= 0 || accepted >= candidates * 0.45)) {
			return OcclusionBucket.OPEN_EXTERIOR;
		}
		if (!seesSky && (accepted <= 48 || (candidates > 0 && accepted < candidates * 0.35))) {
			return OcclusionBucket.CLOSED_INTERIOR;
		}
		return OcclusionBucket.SEMI_OPEN;
	}

	private static LoadBucket classifyBlockEntityLoad(double perFrame) {
		if (perFrame >= 160.0) {
			return LoadBucket.HIGH;
		}
		if (perFrame >= 40.0) {
			return LoadBucket.MEDIUM;
		}
		return LoadBucket.LOW;
	}

	private static LoadBucket classifyParticleDensity(double perSec) {
		if (perSec >= 350.0) {
			return LoadBucket.HIGH;
		}
		if (perSec >= 80.0) {
			return LoadBucket.MEDIUM;
		}
		return LoadBucket.LOW;
	}

	private static CameraMotionBucket classifyCameraMotion(double blocksPerSec) {
		double angularVel = ViewDrivenVisibilityEngine.getInstance()
			.getHysteresis()
			.getSmoothedAngularVelocityDegPerSec();
		if (angularVel >= 95.0) {
			return CameraMotionBucket.FAST_TURN;
		}
		if (blocksPerSec >= 1.5 || angularVel >= 20.0) {
			return CameraMotionBucket.MOVING;
		}
		return CameraMotionBucket.STATIC;
	}

	public String toStorageKey() {
		return dimensionId
			+ "|r" + regionX + "_" + regionZ
			+ "|" + occlusion.tag()
			+ "|" + blockEntityLoad.tag()
			+ "|" + particleDensity.tag()
			+ "|" + cameraMotion.tag();
	}

	public String toShortSummary() {
		return dimensionId
			+ " [reg=(" + regionX + "," + regionZ + ")"
			+ ", oclusão=" + occlusion.tag()
			+ ", BE=" + blockEntityLoad.tag()
			+ ", part=" + particleDensity.tag()
			+ ", câm=" + cameraMotion.tag() + "]";
	}
}
