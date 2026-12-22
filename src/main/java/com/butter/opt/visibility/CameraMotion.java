package com.butter.opt.visibility;

import net.minecraft.client.renderer.state.level.CameraRenderState;

/** Where the camera looks and how fast it is turning. */
public final class CameraMotion {
	private boolean initialized = false;
	private float prevYaw;
	private float prevPitch;
	private long prevTimestampNanos;
	private double smoothedAngularVelocityDegPerSec = 0.0;

	private volatile double lookX = 0.0;
	private volatile double lookY = 0.0;
	private volatile double lookZ = 1.0;

	public void update(CameraRenderState camera) {
		float yaw = camera.yRot;
		float pitch = camera.xRot;
		if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) {
			return;
		}
		double yawRad = Math.toRadians(yaw);
		double pitchRad = Math.toRadians(pitch);
		double cosPitch = Math.cos(pitchRad);
		this.lookX = -Math.sin(yawRad) * cosPitch;
		this.lookY = -Math.sin(pitchRad);
		this.lookZ = Math.cos(yawRad) * cosPitch;

		long now = System.nanoTime();
		if (!initialized) {
			initialized = true;
			smoothedAngularVelocityDegPerSec = 0.0;
		} else {
			double dtSeconds = Math.max(0.001, (now - prevTimestampNanos) / 1_000_000_000.0);
			double instantVel = Math.min(1800.0, Math.hypot(wrapDegrees(yaw - prevYaw), pitch - prevPitch) / dtSeconds);
			// Follows a fast turn at once and calms down more slowly.
			double alpha = instantVel > smoothedAngularVelocityDegPerSec ? 0.55 : 0.18;
			smoothedAngularVelocityDegPerSec = smoothedAngularVelocityDegPerSec * (1.0 - alpha) + instantVel * alpha;
		}
		prevYaw = yaw;
		prevPitch = pitch;
		prevTimestampNanos = now;
	}

	/** Cosine of the angle between the camera's look direction and the direction to the target, in [-1, 1]. */
	public double alignmentScore(double camX, double camY, double camZ, double targetX, double targetY, double targetZ) {
		double dx = targetX - camX;
		double dy = targetY - camY;
		double dz = targetZ - camZ;
		double lenSq = dx * dx + dy * dy + dz * dz;
		if (lenSq < 1.0e-4) {
			return 1.0;
		}
		return (dx * lookX + dy * lookY + dz * lookZ) / Math.sqrt(lenSq);
	}

	public double getSmoothedAngularVelocityDegPerSec() {
		return smoothedAngularVelocityDegPerSec;
	}

	public void reset() {
		initialized = false;
		smoothedAngularVelocityDegPerSec = 0.0;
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
