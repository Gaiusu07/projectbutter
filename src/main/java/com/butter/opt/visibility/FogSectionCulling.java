package com.butter.opt.visibility;

import com.butter.config.ButterConfigManager;
import com.butter.mixin.visibility.LevelRendererStateAccessor;
import com.butter.opt.visibility.occlusion.SectionGeometryBounds;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FogType;

import java.util.Locale;

/**
 * Leaves out terrain sections that the fog covers completely (Sodium's fog occlusion).
 *
 * <p>Vanilla's fog shader mixes every fragment toward the fog color by its distance to the camera;
 * past {@code environmentalEnd}, with an opaque fog color, the fragment comes out exactly the fog
 * color. The distance is interpolated between vertices, so it is never smaller than the nearest
 * point of the section's geometry: a section whose nearest point is past the end draws nothing but
 * fog color. Leaving it out shows what is behind it instead, so this only runs when everything
 * behind is that same color too:
 * <ul>
 *   <li>no sky is drawn this frame (by vanilla's own rules: inside lava or powder snow, under
 *   blindness or darkness, or in a dimension without a skybox such as the Nether), so the
 *   background is the clear color, which is the fog color;</li>
 *   <li>clouds are off, invisible, or fully fogged at that distance.</li>
 * </ul>
 * Under water vanilla still draws the sky, only partly fogged, so water is left alone (Sodium skips
 * the sky there, which changes the view of the surface from below).
 */
public final class FogSectionCulling {
	/** Covers the camera moving inside its block while a prepared frame is reused. */
	private static final float MARGIN = 2.0f;

	private static volatile boolean fogOn;
	private static volatile float environmentalEnd = Float.NaN;
	private static volatile float cloudEnd = Float.NaN;
	private static volatile float colorAlpha;

	private static boolean active;
	private static double camX;
	private static double camY;
	private static double camZ;
	private static float cullDistanceSq;
	private static long frameKey;

	private static long framesActive;
	private static long tested;
	private static long hidden;

	private FogSectionCulling() {
	}

	/** Called with the fog vanilla computed for this frame. */
	public static void onFog(FogData data, boolean enabled) {
		fogOn = enabled;
		environmentalEnd = data.environmentalEnd;
		cloudEnd = data.cloudEnd;
		colorAlpha = data.color != null ? data.color.w : 0.0f;
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.visibility.fogSectionCulling;
	}

	/** Decides for this frame; true when sections may be tested with {@link #isHidden}. */
	public static boolean beginFrame(double x, double y, double z) {
		active = false;
		frameKey = 0L;
		if (!isEnabled() || !fogOn) {
			return false;
		}
		float end = environmentalEnd;
		if (!Float.isFinite(end) || end <= 0.0f || !Mth.equal(colorAlpha, 1.0f)) {
			return false;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.levelRenderer == null) {
			return false;
		}
		LevelRendererStateAccessor renderer = (LevelRendererStateAccessor) mc.levelRenderer;
		LevelRenderState state = renderer.butter$levelRenderState();
		OptionsRenderState options = renderer.butter$optionsRenderState();
		if (state == null || options == null || !skyHidden(state)) {
			return false;
		}
		boolean clouds = options.cloudStatus != CloudStatus.OFF && ARGB.alpha(state.cloudColor) > 0;
		if (clouds && !(cloudEnd <= end)) {
			return false;
		}
		float cull = end + MARGIN;
		active = true;
		camX = x;
		camY = y;
		camZ = z;
		cullDistanceSq = cull * cull;
		frameKey = 0x9E3779B97F4A7C15L
			^ ((long) Mth.floor(x) * 73856093L)
			^ ((long) Mth.floor(y) * 19349663L)
			^ ((long) Mth.floor(z) * 83492791L)
			^ ((long) Float.floatToIntBits(end) << 20);
		framesActive++;
		return true;
	}

	/** Vanilla's addSkyPass conditions for not drawing the sky. */
	private static boolean skyHidden(LevelRenderState state) {
		CameraRenderState camera = state.cameraRenderState;
		if (camera != null) {
			if (camera.fogType == FogType.LAVA || camera.fogType == FogType.POWDER_SNOW) {
				return true;
			}
			if (camera.entityRenderState != null && camera.entityRenderState.doesMobEffectBlockSky) {
				return true;
			}
		}
		return state.skyRenderState != null && state.skyRenderState.skybox == DimensionType.Skybox.NONE;
	}

	/** A key that changes whenever this frame's fog decisions could; 0 when fog culling is off. */
	public static long frameKey() {
		return frameKey;
	}

	/** True when the section's geometry is entirely past the fog end. */
	public static boolean isHidden(int originX, int originY, int originZ, long bounds) {
		if (!active) {
			return false;
		}
		float x0, y0, z0, x1, y1, z1;
		if (bounds == SectionGeometryBounds.UNKNOWN) {
			x0 = -8; y0 = -8; z0 = -8; x1 = 24; y1 = 24; z1 = 24;
		} else {
			x0 = SectionGeometryBounds.get(bounds, 0);
			y0 = SectionGeometryBounds.get(bounds, 1);
			z0 = SectionGeometryBounds.get(bounds, 2);
			x1 = SectionGeometryBounds.get(bounds, 3);
			y1 = SectionGeometryBounds.get(bounds, 4);
			z1 = SectionGeometryBounds.get(bounds, 5);
		}
		double dx = axisGap(camX - originX, x0, x1);
		double dy = axisGap(camY - originY, y0, y1);
		double dz = axisGap(camZ - originZ, z0, z1);
		return dx * dx + dy * dy + dz * dz >= cullDistanceSq;
	}

	private static double axisGap(double c, float lo, float hi) {
		if (c < lo) {
			return lo - c;
		}
		if (c > hi) {
			return c - hi;
		}
		return 0.0;
	}

	public static void endFrame(long frameTested, long frameHidden) {
		tested += frameTested;
		hidden += frameHidden;
	}

	public static long[] counters() {
		return new long[] {framesActive, tested, hidden};
	}

	public static String statsText(long[] start) {
		if (!isEnabled()) {
			return "Corte pela névoa -> desligado" + System.lineSeparator();
		}
		long[] now = counters();
		long frames = now[0] - start[0];
		long t = now[1] - start[1];
		long h = now[2] - start[2];
		if (frames == 0) {
			return "Corte pela névoa -> não atuou (névoa ambiental com céu visível, ou sem névoa ambiental)" + System.lineSeparator();
		}
		return String.format(Locale.ROOT, "Corte pela névoa -> ativo em %d frames, %.0f seções escondidas por frame (%.0f%% das testadas)%n",
			frames, (double) h / frames, t > 0 ? 100.0 * h / t : 0.0);
	}
}
