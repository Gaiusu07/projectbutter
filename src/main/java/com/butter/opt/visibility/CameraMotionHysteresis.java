package com.butter.opt.visibility;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.ShaderPipelineHints;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.learning.WorldPatternLearner;
import net.minecraft.client.renderer.state.level.CameraRenderState;

/**
 * Tracks camera orientation, look direction, and smoothed angular velocity to apply
 * dynamic frustum hysteresis margins during rapid camera rotations.
 */
public final class CameraMotionHysteresis {
	private boolean initialized = false;
	private float prevYaw;
	private float prevPitch;
	private long prevTimestampNanos;
	private double smoothedAngularVelocityDegPerSec = 0.0;

	private volatile double lookX = 0.0;
	private volatile double lookY = 0.0;
	private volatile double lookZ = 1.0;
	private volatile double baseHalfConeCos = 0.25;
	private volatile double dynamicHalfConeCos = 0.25;
	private volatile double dynamicMarginDegrees = 0.0;

	public void update(CameraRenderState camera) {
		if (camera == null) {
			return;
		}

		long now = System.nanoTime();
		float yaw = camera.yRot;
		float pitch = camera.xRot;

		double yawRad = Math.toRadians(yaw);
		double pitchRad = Math.toRadians(pitch);
		double cosPitch = Math.cos(pitchRad);

		this.lookX = -Math.sin(yawRad) * cosPitch;
		this.lookY = -Math.sin(pitchRad);
		this.lookZ = Math.cos(yawRad) * cosPitch;

		if (!initialized) {
			initialized = true;
			prevYaw = yaw;
			prevPitch = pitch;
			prevTimestampNanos = now;
			smoothedAngularVelocityDegPerSec = 0.0;
		} else {
			double dtSeconds = Math.max(0.001, (now - prevTimestampNanos) / 1_000_000_000.0);
			double dYaw = wrapDegrees(yaw - prevYaw);
			double dPitch = pitch - prevPitch;
			double instantDeg = Math.hypot(dYaw, dPitch);
			double instantVel = Math.min(1800.0, instantDeg / dtSeconds);

			// Fast attack, slower decay so fast turns keep expanded hysteresis briefly.
			double alpha = instantVel > smoothedAngularVelocityDegPerSec ? 0.55 : 0.18;
			smoothedAngularVelocityDegPerSec =
				smoothedAngularVelocityDegPerSec * (1.0 - alpha) + instantVel * alpha;

			prevYaw = yaw;
			prevPitch = pitch;
			prevTimestampNanos = now;
		}

		ButterConfig config = ButterConfigManager.get();
		ShaderPipelineHints hints = ButterVulkanApi.getInstance().getActivePipelineHints();
		boolean hysteresisEnabled = config.visibility.dynamicFrustumHysteresis
			&& !hints.isOptimizationDisabled(ShaderPipelineHints.OptimizationFlag.DYNAMIC_FRUSTUM_HYSTERESIS);

		double baseFov = camera.hudFov > 1.0f ? camera.hudFov : 70.0;
		// Approximate diagonal half-cone + 12 deg safety margin for 16x16x16 section radius.
		double baseHalfAngle = Math.min(89.0, baseFov * 0.72 + 12.0);
		double extraAngle = 0.0;
		if (hysteresisEnabled) {
			double sensitivity = WorldPatternLearner.getInstance()
				.getActiveAdjustments()
				.resolveHysteresisSensitivity(config.visibility.hysteresisSensitivity);
			extraAngle = Math.min(35.0, smoothedAngularVelocityDegPerSec * sensitivity * 0.12);
		}

		this.dynamicMarginDegrees = extraAngle;
		this.baseHalfConeCos = Math.cos(Math.toRadians(baseHalfAngle));
		this.dynamicHalfConeCos = Math.cos(Math.toRadians(Math.min(135.0, baseHalfAngle + extraAngle)));
	}

	/**
	 * Returns dot product between camera look vector and direction to target point in [-1, 1].
	 */
	public double alignmentScore(double camX, double camY, double camZ, double targetX, double targetY, double targetZ) {
		double dx = targetX - camX;
		double dy = targetY - camY;
		double dz = targetZ - camZ;
		double lenSq = dx * dx + dy * dy + dz * dz;
		if (lenSq < 1.0e-4) {
			return 1.0;
		}
		double invLen = 1.0 / Math.sqrt(lenSq);
		return (dx * lookX + dy * lookY + dz * lookZ) * invLen;
	}

	/**
	 * Checks whether a 16x16x16 section centered at {@code (centerX, centerY, centerZ)} falls
	 * within the dynamically expanded view cone around the camera.
	 */
	public boolean isWithinViewCone(double camX, double camY, double camZ, double centerX, double centerY, double centerZ) {
		double dx = centerX - camX;
		double dy = centerY - camY;
		double dz = centerZ - camZ;
		double distSq = dx * dx + dy * dy + dz * dz;

		// Always keep immediate surrounding sections (within 28 blocks) to prevent near-plane clipping.
		if (distSq <= 28.0 * 28.0) {
			return true;
		}

		double dist = Math.sqrt(distSq);
		double dot = (dx * lookX + dy * lookY + dz * lookZ) / dist;
		// Account for section bounding sphere (~13.86 blocks) angular radius at distance.
		double sectionAngularPadding = Math.min(0.45, 14.0 / dist);
		return (dot + sectionAngularPadding) >= dynamicHalfConeCos;
	}

	public double getSmoothedAngularVelocityDegPerSec() {
		return smoothedAngularVelocityDegPerSec;
	}

	private double syncedPosX;
	private double syncedPosY;
	private double syncedPosZ;
	private float syncedYaw;
	private float syncedPitch;
	private boolean hasSyncedPose = false;

	public boolean hasCameraMovedBeyondThreshold(
		double camX,
		double camY,
		double camZ,
		float camYaw,
		float camPitch,
		boolean hysteresisEnabled
	) {
		if (!hasSyncedPose) {
			return true;
		}
		double dx = camX - syncedPosX;
		double dy = camY - syncedPosY;
		double dz = camZ - syncedPosZ;
		double posThreshSq = 0.0625; // 0.25 blocks
		if (dx * dx + dy * dy + dz * dz > posThreshSq) {
			return true;
		}
		double dYaw = Math.abs(wrapDegrees(camYaw - syncedYaw));
		double dPitch = Math.abs(camPitch - syncedPitch);
		double angThresh = hysteresisEnabled ? Math.max(1.5, dynamicMarginDegrees * 0.25) : 0.25;
		return dYaw > angThresh || dPitch > angThresh;
	}

	public void markVisibilityCacheSynced(double camX, double camY, double camZ, float camYaw, float camPitch) {
		this.syncedPosX = camX;
		this.syncedPosY = camY;
		this.syncedPosZ = camZ;
		this.syncedYaw = camYaw;
		this.syncedPitch = camPitch;
		this.hasSyncedPose = true;
	}

	public void resetSync() {
		this.hasSyncedPose = false;
	}

	public double getDynamicMarginDegrees() {
		return dynamicMarginDegrees;
	}

	public double getBaseHalfConeCos() {
		return baseHalfConeCos;
	}

	private static double wrapDegrees(double angle) {
		double wrapped = angle % 360.0;
		if (wrapped >= 180.0) {
			wrapped -= 360.0;
		}
		if (wrapped < -180.0) {
			wrapped += 360.0;
		}
		return wrapped;
	}
}
