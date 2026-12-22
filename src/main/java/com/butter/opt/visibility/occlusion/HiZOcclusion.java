package com.butter.opt.visibility.occlusion;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.opt.visibility.gpu.GpuOcclusionCuller;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.nio.ByteOrder;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * Hierarchical-Z occlusion culling of terrain sections on the CPU, after Polydium's approach for this API
 * (which has no compute shaders or shader-writable buffers). {@link GpuOcclusionCuller} goes below the API to
 * test on the GPU and is used instead whenever it can run.
 *
 * <ol>
 *   <li>Mid main pass, right after opaque terrain and before entities, the main pass is closed,
 *   a full-screen pass reduces the depth buffer to {@value #WIDTH}x{@value #HEIGHT} texels holding
 *   the farthest depth each covers, the result is copied to a mappable buffer, and the main pass
 *   resumes on the same targets without clearing. Only terrain is in it: moving entities never
 *   hide anything.</li>
 *   <li>The copy is read back asynchronously through a ring of buffers, together with the exact
 *   view-projection and camera position of the frame it came from.</li>
 *   <li>While building the frame's draw commands, each visible section's tight geometry box is
 *   projected with that captured matrix and compared with a CPU depth pyramid: a box whose
 *   nearest point lies behind the farthest occluder over its whole footprint is not drawn.</li>
 * </ol>
 *
 * The tests cost render thread time and save GPU time, so by default this only runs while the GPU is
 * the limit ({@link GpuLimitMonitor}).
 *
 * <p>Conservative rules: boxes partly off the captured screen or crossing the near plane are drawn, and
 * nothing is hidden or captured while the camera changes place (turning is fine). A moved camera sees past
 * the edges of close occluders, into openings the capture knows nothing about, and with the terrain changing
 * on screen the captures cost the GPU as much as they save. Depth is reversed-Z (near = 1, far = 0), as in
 * this version.
 */
public final class HiZOcclusion {
	public static final int WIDTH = 320;
	public static final int HEIGHT = 180;
	private static final int SLOTS = 3;
	/** A capture costs the GPU time of its own, so they are spaced out at high frame rates. */
	private static final long TURNING_INTERVAL_NANOS = 15_000_000L;
	private static final long STILL_INTERVAL_NANOS = 40_000_000L;
	/** Data older than both is not used. */
	private static final int MAX_DATA_AGE_FRAMES = 20;
	private static final long MAX_DATA_AGE_NANOS = 250_000_000L;
	/** Distance, in blocks, from which the camera counts as having moved. */
	private static final double STILL_MOVE = 1.0e-3;
	private static final double MIN_HIDDEN_SHARE = 0.30;
	private static final long PAYOFF_NANOS = 1_000_000_000L;
	private static final long REST_NANOS = 8_000_000_000L;
	private static final float BASE_INFLATE = 0.25f;
	private static final float NEAR_W = 0.1f;
	private static final float DEPTH_MARGIN = 0.002f;
	private static final int MAX_TEXELS_PER_SIDE = 4;
	/** Sections around the camera whose changes discard the captured depth. */
	private static final int REPLACED_RADIUS = 2;

	private static final HiZOcclusion INSTANCE = new HiZOcclusion();

	public static HiZOcclusion getInstance() {
		return INSTANCE;
	}

	private final Slot[] ring = new Slot[SLOTS];
	private RenderPipeline pipeline;
	private GpuTexture target;
	private GpuTextureView targetView;
	private Boolean vulkanBackend;
	private boolean tripped;

	// This frame (render thread).
	private final Matrix4f projection = new Matrix4f();
	private boolean projectionSet;
	private final Matrix4f frameViewProj = new Matrix4f();
	private double frameX;
	private double frameY;
	private double frameZ;
	private boolean frameReady;
	private boolean cameraStill;
	private double eyeX;
	private double eyeY;
	private double eyeZ;
	private long frameNumber;
	private RenderTarget mainTarget;
	private RenderPass resumedPass;

	// Last capture issued.
	private final Matrix4f lastCaptureViewProj = new Matrix4f();
	private long lastCaptureNanos;
	private boolean captured;
	private double lastCaptureX;
	private double lastCaptureY;
	private double lastCaptureZ;
	private long generation;

	// Latest completed readback.
	private final float[] latestDepth = new float[WIDTH * HEIGHT];
	private final Matrix4f latestViewProj = new Matrix4f();
	private double latestX;
	private double latestY;
	private double latestZ;
	private double latestEyeX;
	private double latestEyeY;
	private double latestEyeZ;
	private long latestFrame;
	private long latestNanos;
	private long latestVersion;
	private boolean hasLatest;
	private boolean pyramidDirty;
	private final float[][] pyramid;
	private final int[] levelWidth;
	private final int[] levelHeight;
	private boolean zeroToOne = true;

	// Test state for the frame being prepared.
	private boolean testing;
	private float m00, m01, m02, m03, m10, m11, m12, m13, m20, m21, m22, m23, m30, m31, m32, m33;

	// Stats (render thread).
	private long captures;
	private long readbacks;
	private long cullingFrames;
	private long movedFrames;
	private long tested;
	private long hidden;
	private long testNanos;

	// Written by any thread that swaps a mesh.
	private volatile boolean terrainReplaced;
	private volatile int cameraSectionX;
	private volatile int cameraSectionY;
	private volatile int cameraSectionZ;
	private int discardFrames;

	private boolean resting;
	private long payoffSince;
	private long payoffTested;
	private long payoffHidden;

	private HiZOcclusion() {
		int levels = 1;
		for (int w = WIDTH, h = HEIGHT; w > 1 || h > 1; w = Math.max(1, (w + 1) >> 1), h = Math.max(1, (h + 1) >> 1)) {
			levels++;
		}
		pyramid = new float[levels][];
		levelWidth = new int[levels];
		levelHeight = new int[levels];
		int w = WIDTH;
		int h = HEIGHT;
		for (int l = 0; l < levels; l++) {
			levelWidth[l] = w;
			levelHeight[l] = h;
			pyramid[l] = l == 0 ? latestDepth : new float[w * h];
			w = Math.max(1, (w + 1) >> 1);
			h = Math.max(1, (h + 1) >> 1);
		}
		ButterConfigManager.addListener(ignored -> tripped = false);
	}

	/** On, supported and, in automatic mode, while the GPU is what limits the frame rate. */
	public boolean isEnabled() {
		return isAvailable() && (!ButterConfigManager.get().visibility.hiZOnlyWhenGpuLimited
			|| (GpuLimitMonitor.getInstance().isGpuLimited() && !resting));
	}

	private boolean isAvailable() {
		if (tripped) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled || !config.visibility.hiZOcclusionCulling) {
			return false;
		}
		if (ButterVulkanApi.isShaderBackendActive() || GpuOcclusionCuller.getInstance().replacesCpuPath()) {
			return false;
		}
		if (vulkanBackend == null) {
			GpuDevice device = RenderSystem.tryGetDevice();
			if (device == null) {
				return false;
			}
			String backend = device.getDeviceInfo().backendName();
			vulkanBackend = backend != null && backend.toLowerCase(Locale.ROOT).contains("vulkan");
			zeroToOne = device.getDeviceInfo().isZZeroToOne();
			if (!vulkanBackend) {
				ButterClientMod.LOGGER.info("[Butter] Hi-Z occlusion culling needs the Vulkan backend (current: {}); off.", backend);
			}
		}
		return vulkanBackend;
	}

	/** The level projection exactly as uploaded for this frame (GameRenderer.renderLevel). */
	public void setProjection(Matrix4fc matrix) {
		projection.set(matrix);
		projectionSet = true;
	}

	/** This frame's view-projection, for camera-relative positions; false before the projection is known. */
	public boolean viewProjection(Matrix4fc modelView, Matrix4f out) {
		if (!projectionSet) {
			return false;
		}
		projection.mul(modelView, out);
		return true;
	}

	/**
	 * Automatic mode: when a second of tests hides few sections (open plains, fast flight), the captures cost
	 * the GPU more than they save; stop, and look again some seconds later.
	 */
	private void updateRest() {
		long now = System.nanoTime();
		if (resting) {
			if (now - payoffSince >= REST_NANOS) {
				resting = false;
				startPayoffWindow(now);
			}
			return;
		}
		if (now - payoffSince < PAYOFF_NANOS) {
			return;
		}
		long testedNow = tested - payoffTested;
		resting = testedNow > 0L && hidden - payoffHidden < testedNow * MIN_HIDDEN_SHARE;
		startPayoffWindow(now);
	}

	private void startPayoffWindow(long now) {
		payoffSince = now;
		payoffTested = tested;
		payoffHidden = hidden;
	}

	/** Called by the region path before it builds this frame's commands. */
	public void beginFrame(Matrix4fc modelView, double camX, double camY, double camZ) {
		frameNumber++;
		updateRest();
		cameraSectionX = (int) Math.floor(camX) >> 4;
		cameraSectionY = (int) Math.floor(camY) >> 4;
		cameraSectionZ = (int) Math.floor(camZ) >> 4;
		discardIfTerrainReplaced();
		frameReady = false;
		if (!projectionSet || modelView == null || !isEnabled()) {
			return;
		}
		projection.mul(modelView, frameViewProj);
		frameX = camX;
		frameY = camY;
		frameZ = camZ;
		double lastEyeX = eyeX;
		double lastEyeY = eyeY;
		double lastEyeZ = eyeZ;
		locateEye(frameViewProj);
		cameraStill = isStill(eyeX - lastEyeX, eyeY - lastEyeY, eyeZ - lastEyeZ);
		frameReady = true;
	}

	/**
	 * Where the frame is really seen from: the camera position plus what the matrices add to it, such as view
	 * bobbing. It is the point that projects to x = y = w = 0.
	 */
	private void locateEye(Matrix4f m) {
		double ax = m.m00(), ay = m.m10(), az = m.m20();
		double bx = m.m01(), by = m.m11(), bz = m.m21();
		double cx = m.m03(), cy = m.m13(), cz = m.m23();
		double bcx = by * cz - bz * cy, bcy = bz * cx - bx * cz, bcz = bx * cy - by * cx;
		double cax = cy * az - cz * ay, cay = cz * ax - cx * az, caz = cx * ay - cy * ax;
		double abx = ay * bz - az * by, aby = az * bx - ax * bz, abz = ax * by - ay * bx;
		double scale = -1.0 / (ax * bcx + ay * bcy + az * bcz);
		eyeX = frameX + (m.m30() * bcx + m.m31() * cax + m.m33() * abx) * scale;
		eyeY = frameY + (m.m30() * bcy + m.m31() * cay + m.m33() * aby) * scale;
		eyeZ = frameZ + (m.m30() * bcz + m.m31() * caz + m.m33() * abz) * scale;
	}

	private static boolean isStill(double dx, double dy, double dz) {
		return dx * dx + dy * dy + dz * dz <= STILL_MOVE * STILL_MOVE;
	}

	// ---- Capture -------------------------------------------------------------------------------

	public void beginMainPass(RenderTarget target) {
		mainTarget = target;
		resumedPass = null;
	}

	/** The pass the rest of the main pass must use, when a capture replaced it; null otherwise. */
	public RenderPass endMainPass() {
		RenderPass resumed = resumedPass;
		resumedPass = null;
		mainTarget = null;
		frameReady = false; // a frame that skips beginFrame must not capture with old matrices
		return resumed;
	}

	/**
	 * Between opaque terrain and entities: when a capture is due, ends {@code pass}, reduces and
	 * copies the depth, and returns the resumed main pass; otherwise returns {@code pass}.
	 */
	public RenderPass captureIfDue(RenderPass pass) {
		RenderTarget main = mainTarget;
		if (main == null || pass == null || !frameReady || !isCaptureDue()) {
			return pass;
		}
		CompiledRenderPipeline compiled;
		try {
			ensureResources();
			compiled = RenderSystem.getCompiledPipeline(pipeline);
		} catch (Throwable t) {
			trip("setup", t);
			return pass;
		}
		Slot slot = freeSlot();
		if (slot == null) {
			return pass;
		}
		GpuTextureView depthView = main.getDepthTextureView();
		GpuTextureView colorView = main.getColorTextureView();
		if (depthView == null || colorView == null) {
			return pass;
		}

		pass.close();
		CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
		try {
			try (RenderPass reduce = encoder.createRenderPass(() -> "Butter Hi-Z depth", targetView, Optional.empty())) {
				reduce.setPipeline(compiled);
				reduce.setUniform("DepthSampler", depthView, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
				reduce.draw(3, 1, 0, 0);
			}
			long gen = generation;
			slot.pending = true;
			slot.viewProj.set(frameViewProj);
			slot.x = frameX;
			slot.y = frameY;
			slot.z = frameZ;
			slot.eyeX = eyeX;
			slot.eyeY = eyeY;
			slot.eyeZ = eyeZ;
			slot.frame = frameNumber;
			slot.nanos = System.nanoTime();
			encoder.copyTextureToBuffer(target, slot.buffer, 0L, () -> complete(slot, gen), 0);
			captures++;
			lastCaptureViewProj.set(frameViewProj);
			lastCaptureNanos = slot.nanos;
			captured = true;
			lastCaptureX = frameX;
			lastCaptureY = frameY;
			lastCaptureZ = frameZ;
		} catch (Throwable t) {
			slot.pending = false;
			trip("capture", t);
		}
		frameReady = false;
		// Always resume: the rest of the frame draws into the main targets, depth kept.
		RenderPass resumed = encoder.createRenderPass(
			() -> "Main pass (resumed after Butter Hi-Z capture)",
			colorView,
			Optional.empty(),
			depthView,
			OptionalDouble.empty()
		);
		RenderSystem.bindDefaultUniforms(resumed);
		resumedPass = resumed;
		return resumed;
	}

	private boolean isCaptureDue() {
		if (!cameraStill) {
			return false;
		}
		long since = System.nanoTime() - lastCaptureNanos;
		if (!captured || since >= STILL_INTERVAL_NANOS) {
			return true;
		}
		if (since < TURNING_INTERVAL_NANOS) {
			return false;
		}
		return !frameViewProj.equals(lastCaptureViewProj, 1.0e-5f)
			|| frameX != lastCaptureX || frameY != lastCaptureY || frameZ != lastCaptureZ;
	}

	private Slot freeSlot() {
		for (Slot slot : ring) {
			if (slot != null && !slot.pending) {
				return slot;
			}
		}
		return null;
	}

	private void ensureResources() {
		GpuDevice device = RenderSystem.getDevice();
		if (pipeline == null) {
			pipeline = RenderPipeline.builder()
				.withLocation(Identifier.fromNamespaceAndPath("butter", "pipeline/hiz_depth"))
				.withBindGroupLayout(BindGroupLayout.builder().withUniform("DepthSampler", UniformType.COMBINED_IMAGE_SAMPLER).build())
				.withVertexShader(Identifier.fromNamespaceAndPath("butter", "core/hiz_depth"))
				.withFragmentShader(Identifier.fromNamespaceAndPath("butter", "core/hiz_depth"))
				.withShaderDefine("OUT_WIDTH", WIDTH)
				.withShaderDefine("OUT_HEIGHT", HEIGHT)
				.withColorTargetState(new ColorTargetState(Optional.empty(), GpuFormat.R32_FLOAT, ColorTargetState.WRITE_RED))
				.withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
				.withCull(false)
				.build();
		}
		if (target == null || target.isClosed()) {
			target = device.createTexture(() -> "Butter Hi-Z depth",
				GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_COPY_SRC, GpuFormat.R32_FLOAT, WIDTH, HEIGHT, 1, 1);
			targetView = device.createTextureView(target);
		}
		for (int i = 0; i < SLOTS; i++) {
			if (ring[i] == null || ring[i].buffer.isClosed()) {
				ring[i] = new Slot(device.createBuffer(() -> "Butter Hi-Z readback",
					GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST, (long) WIDTH * HEIGHT * Float.BYTES));
			}
		}
	}

	private void complete(Slot slot, long gen) {
		slot.pending = false;
		if (gen != generation) {
			return;
		}
		try (GpuBufferSlice.MappedView view = slot.buffer.map(true, false)) {
			view.data().order(ByteOrder.nativeOrder()).asFloatBuffer().get(0, latestDepth);
		} catch (Throwable t) {
			trip("readback", t);
			return;
		}
		latestViewProj.set(slot.viewProj);
		latestX = slot.x;
		latestY = slot.y;
		latestZ = slot.z;
		latestEyeX = slot.eyeX;
		latestEyeY = slot.eyeY;
		latestEyeZ = slot.eyeZ;
		latestFrame = slot.frame;
		latestNanos = slot.nanos;
		hasLatest = true;
		latestVersion++;
		pyramidDirty = true;
		readbacks++;
	}

	// ---- Testing -------------------------------------------------------------------------------

	/**
	 * Starts this frame's tests; false when no usable data (nothing read back yet, data too old,
	 * or the camera moved since the capture). Render thread, after {@link #beginFrame}.
	 */
	public boolean beginTests() {
		testing = false;
		if (!hasLatest || !isEnabled()
			|| (frameNumber - latestFrame > MAX_DATA_AGE_FRAMES && System.nanoTime() - latestNanos > MAX_DATA_AGE_NANOS)) {
			return false;
		}
		if (!isStill(eyeX - latestEyeX, eyeY - latestEyeY, eyeZ - latestEyeZ)) {
			movedFrames++;
			return false;
		}
		if (pyramidDirty) {
			buildPyramid();
			pyramidDirty = false;
		}
		Matrix4f m = latestViewProj;
		m00 = m.m00(); m01 = m.m01(); m02 = m.m02(); m03 = m.m03();
		m10 = m.m10(); m11 = m.m11(); m12 = m.m12(); m13 = m.m13();
		m20 = m.m20(); m21 = m.m21(); m22 = m.m22(); m23 = m.m23();
		m30 = m.m30(); m31 = m.m31(); m32 = m.m32(); m33 = m.m33();
		testing = true;
		cullingFrames++;
		return true;
	}

	/** Identifies the data the current tests use, for command reuse; -1 when not culling. */
	public long testVersion() {
		return testing ? latestVersion : -1L;
	}

	public void endTests(long testedCount, long hiddenCount, long nanos) {
		tested += testedCount;
		hidden += hiddenCount;
		testNanos += nanos;
	}

	/**
	 * Whether the section at block origin {@code (ox, oy, oz)} with packed geometry
	 * {@code bounds} was entirely behind terrain in the captured frame.
	 */
	public boolean isOccluded(int ox, int oy, int oz, long bounds) {
		if (!testing) {
			return false;
		}
		float x0, y0, z0, x1, y1, z1;
		if (bounds == SectionGeometryBounds.UNKNOWN) {
			x0 = 0; y0 = 0; z0 = 0; x1 = 16; y1 = 16; z1 = 16;
		} else {
			x0 = SectionGeometryBounds.get(bounds, 0);
			y0 = SectionGeometryBounds.get(bounds, 1);
			z0 = SectionGeometryBounds.get(bounds, 2);
			x1 = SectionGeometryBounds.get(bounds, 3);
			y1 = SectionGeometryBounds.get(bounds, 4);
			z1 = SectionGeometryBounds.get(bounds, 5);
		}
		float bx0 = (float) (ox - latestX) + x0 - BASE_INFLATE;
		float by0 = (float) (oy - latestY) + y0 - BASE_INFLATE;
		float bz0 = (float) (oz - latestZ) + z0 - BASE_INFLATE;
		float bx1 = (float) (ox - latestX) + x1 + BASE_INFLATE;
		float by1 = (float) (oy - latestY) + y1 + BASE_INFLATE;
		float bz1 = (float) (oz - latestZ) + z1 + BASE_INFLATE;

		float minX = Float.POSITIVE_INFINITY;
		float minY = Float.POSITIVE_INFINITY;
		float maxX = Float.NEGATIVE_INFINITY;
		float maxY = Float.NEGATIVE_INFINITY;
		float nearest = Float.NEGATIVE_INFINITY;
		for (int c = 0; c < 8; c++) {
			float x = (c & 1) == 0 ? bx0 : bx1;
			float y = (c & 2) == 0 ? by0 : by1;
			float z = (c & 4) == 0 ? bz0 : bz1;
			float w = m03 * x + m13 * y + m23 * z + m33;
			if (w <= NEAR_W) {
				return false; // touches or crosses the near plane: keep
			}
			float inv = 1.0f / w;
			float nx = (m00 * x + m10 * y + m20 * z + m30) * inv;
			float ny = (m01 * x + m11 * y + m21 * z + m31) * inv;
			float nz = (m02 * x + m12 * y + m22 * z + m32) * inv;
			float depth = zeroToOne ? nz : nz * 0.5f + 0.5f;
			if (nx < minX) minX = nx;
			if (nx > maxX) maxX = nx;
			if (ny < minY) minY = ny;
			if (ny > maxY) maxY = ny;
			if (depth > nearest) nearest = depth;
		}
		if (minX < -1.0f || maxX > 1.0f || minY < -1.0f || maxY > 1.0f) {
			return false; // partly outside the captured view: no depth to compare against
		}
		int px0 = clamp((int) ((minX * 0.5f + 0.5f) * WIDTH), WIDTH);
		int px1 = clamp((int) ((maxX * 0.5f + 0.5f) * WIDTH), WIDTH);
		int py0 = clamp((int) ((minY * 0.5f + 0.5f) * HEIGHT), HEIGHT);
		int py1 = clamp((int) ((maxY * 0.5f + 0.5f) * HEIGHT), HEIGHT);
		int size = Math.max(px1 - px0, py1 - py0) + 1;
		int level = 0;
		while ((size >> level) > MAX_TEXELS_PER_SIDE && level < pyramid.length - 1) {
			level++;
		}
		float[] depths = pyramid[level];
		int lw = levelWidth[level];
		int tx0 = px0 >> level;
		int tx1 = px1 >> level;
		int ty0 = py0 >> level;
		int ty1 = py1 >> level;
		float farthest = 1.0f;
		for (int ty = ty0; ty <= ty1; ty++) {
			int row = ty * lw;
			for (int tx = tx0; tx <= tx1; tx++) {
				float d = depths[row + tx];
				if (d < farthest) {
					farthest = d;
					if (farthest <= nearest) {
						return false; // something on its footprint is farther than the box
					}
				}
			}
		}
		return nearest * (1.0f + DEPTH_MARGIN) < farthest;
	}

	private static int clamp(int v, int size) {
		return v < 0 ? 0 : Math.min(v, size - 1);
	}

	/** Level n + 1 holds the farthest (smallest, reversed-Z) depth of each 2x2 block of level n. */
	private void buildPyramid() {
		for (int l = 1; l < pyramid.length; l++) {
			float[] src = pyramid[l - 1];
			float[] dst = pyramid[l];
			int sw = levelWidth[l - 1];
			int sh = levelHeight[l - 1];
			int dw = levelWidth[l];
			int dh = levelHeight[l];
			for (int y = 0; y < dh; y++) {
				int sy0 = y << 1;
				int sy1 = Math.min(sy0 + 1, sh - 1);
				for (int x = 0; x < dw; x++) {
					int sx0 = x << 1;
					int sx1 = Math.min(sx0 + 1, sw - 1);
					float a = Math.min(src[sy0 * sw + sx0], src[sy0 * sw + sx1]);
					float b = Math.min(src[sy1 * sw + sx0], src[sy1 * sw + sx1]);
					dst[y * dw + x] = Math.min(a, b);
				}
			}
		}
	}

	// ---- Lifecycle and stats -------------------------------------------------------------------

	/**
	 * A section that already had terrain got a new mesh: close to the camera, what it used to hide may show now,
	 * and the captured depth does not know. Everything is drawn until the next capture arrives. Any thread.
	 */
	public void onTerrainReplaced(int sectionX, int sectionY, int sectionZ) {
		if (Math.abs(sectionX - cameraSectionX) <= REPLACED_RADIUS
			&& Math.abs(sectionY - cameraSectionY) <= REPLACED_RADIUS
			&& Math.abs(sectionZ - cameraSectionZ) <= REPLACED_RADIUS) {
			terrainReplaced = true;
		}
	}

	private void discardIfTerrainReplaced() {
		if (terrainReplaced) {
			terrainReplaced = false;
			discardFrames = 2; // the change may only be drawn from the next frame on
		}
		if (discardFrames > 0) {
			discardFrames--;
			generation++;
			hasLatest = false;
			captured = false;
		}
	}

	/** Forgets all depth data (world change, terrain reset); in-flight readbacks are ignored. */
	public void reset() {
		generation++;
		hasLatest = false;
		testing = false;
		frameReady = false;
		captured = false;
	}

	private void trip(String stage, Throwable t) {
		if (!tripped) {
			tripped = true;
			ButterClientMod.LOGGER.warn("[Butter] Hi-Z occlusion culling disabled after an error in {}.", stage, t);
		}
	}

	public long[] counters() {
		return new long[] {captures, readbacks, cullingFrames, movedFrames, tested, hidden, testNanos};
	}

	public String statsText(long[] start, int frames) {
		long[] now = counters();
		long[] d = new long[now.length];
		for (int i = 0; i < now.length; i++) {
			d[i] = now[i] - (start != null && i < start.length ? start[i] : 0L);
		}
		if (isAvailable() && !isEnabled()) {
			return String.format(Locale.ROOT, "Hi-Z occlusion -> waiting: the GPU is not the limit (waiting for it: %.0f%% of the frame)%n",
				100.0 * GpuLimitMonitor.getInstance().waitShare());
		}
		if (!isEnabled()) {
			return String.format(Locale.ROOT, "Hi-Z occlusion -> off%s%n", tripped ? " (after an error, see the log)" : "");
		}
		double hiddenPct = d[4] > 0 ? 100.0 * d[5] / d[4] : 0.0;
		double perFrameUs = d[2] > 0 ? d[6] / 1e3 / d[2] : 0.0;
		double hiddenPerFrame = d[2] > 0 ? (double) d[5] / d[2] : 0.0;
		return String.format(Locale.ROOT,
			"Hi-Z occlusion -> captures: %d, read back: %d | frames culled: %d of %d (%d not culled because of movement) | sections tested: %d, hidden: %d (%.1f%%, %.0f per frame) | test: %.0f µs per frame%n",
			d[0], d[1], d[2], frames, d[3], d[4], d[5], hiddenPct, hiddenPerFrame, perFrameUs);
	}

	private static final class Slot {
		final GpuBuffer buffer;
		final Matrix4f viewProj = new Matrix4f();
		volatile boolean pending;
		double x;
		double y;
		double z;
		double eyeX;
		double eyeY;
		double eyeZ;
		long frame;
		long nanos;

		Slot(GpuBuffer buffer) {
			this.buffer = buffer;
		}
	}
}
