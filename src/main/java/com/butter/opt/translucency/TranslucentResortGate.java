package com.butter.opt.translucency;

import com.butter.config.ButterConfigManager;
import net.minecraft.world.phys.Vec3;

/**
 * Every frame vanilla walks the nearby visible sections and an eighth of the rest, asking each whether its translucent
 * faces need sorting again, even while the camera does not move. Once the camera has stayed exactly still for
 * {@link #STILL_FRAMES} frames with no section mesh arriving (enough for that rotation to have visited every section
 * with the current view), the walk only runs every {@link #STILL_EVERY}th frame. Any movement or new mesh brings back
 * the walk on every frame. Sorting results are the same; a late sort result could be noticed up to half a second later
 * while standing still.
 */
public final class TranslucentResortGate {
	private static final int STILL_FRAMES = 16;
	private static final int STILL_EVERY = 30;

	private static double lastX = Double.NaN;
	private static double lastY;
	private static double lastZ;
	private static int stillFrames;
	private static volatile boolean meshArrived;
	private static long skipped;

	private TranslucentResortGate() {
	}

	/** A section got a new mesh (any thread). */
	public static void noteMesh() {
		meshArrived = true;
	}

	/** Render thread, before vanilla's resort walk: true to skip it this frame. */
	public static boolean shouldSkip(Vec3 cam) {
		if (cam == null || !ButterConfigManager.get().general.modEnabled || !ButterConfigManager.get().vulkanChunk.asyncTranslucencySort) {
			stillFrames = 0;
			return false;
		}
		boolean still = cam.x == lastX && cam.y == lastY && cam.z == lastZ && !meshArrived;
		meshArrived = false;
		lastX = cam.x;
		lastY = cam.y;
		lastZ = cam.z;
		if (!still) {
			stillFrames = 0;
			return false;
		}
		stillFrames++;
		if (stillFrames <= STILL_FRAMES || stillFrames % STILL_EVERY == 0) {
			return false;
		}
		skipped++;
		return true;
	}

	public static long skipped() {
		return skipped;
	}
}
