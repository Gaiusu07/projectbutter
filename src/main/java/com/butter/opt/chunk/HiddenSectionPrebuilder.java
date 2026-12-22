package com.butter.opt.chunk;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.mixin.visibility.ViewAreaAccessor;
import com.butter.opt.modpack.ModCompatDetector;
import net.minecraft.client.Minecraft;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;

import java.util.Arrays;

/**
 * Builds the sections around the player that are not in view (buried caves above all) while nothing else needs
 * building. Vanilla builds a section when it first comes into view, so stepping into a cave asks for all of it in
 * one frame, and the render thread has to copy the blocks of every one of those sections right then.
 *
 * <p>Hidden sections never compete with visible ones: a few start at a time, only in a frame where no visible
 * section needed a build, the build queue is empty and the camera is not moving fast. Once started they are
 * ordinary builds, and a section that comes into view before its turn is built by vanilla as usual. Only first
 * builds are done; a hidden section that changes later waits until it is seen, as in vanilla.
 */
public final class HiddenSectionPrebuilder {
	private static final HiddenSectionPrebuilder INSTANCE = new HiddenSectionPrebuilder();
	private static final int RADIUS_CHUNKS = 8;
	/** Sections of one column started together: they share most of the block copies a build needs. */
	private static final int MAX_PER_PASS = 4;
	private static final long PASS_INTERVAL_NANOS = 20_000_000L;
	/** After a full look around with nothing to build, wait this long (or for the camera to change chunk). */
	private static final long REST_NANOS = 1_000_000_000L;
	private static final int MAX_COLUMNS_PER_PASS = 24;
	/** Blocks per second. Faster than sprint-jumping, the hidden sections would be left behind before being seen. */
	private static final double MAX_SPEED = 12.0;
	private static final long SPEED_SAMPLE_NANOS = 250_000_000L;

	/** Column offsets inside the radius, nearest first. */
	private static final int[] COLUMNS = columnsByDistance();

	private long lastPass;
	private long restUntil;
	private int cursor;
	private long cameraColumn = Long.MIN_VALUE;
	private Vec3 speedFrom;
	private long speedSince;
	private boolean fast;
	private long started;

	private HiddenSectionPrebuilder() {
	}

	public static HiddenSectionPrebuilder getInstance() {
		return INSTANCE;
	}

	private static int[] columnsByDistance() {
		int side = RADIUS_CHUNKS * 2 + 1;
		int[] packed = new int[side * side];
		int n = 0;
		for (int dx = -RADIUS_CHUNKS; dx <= RADIUS_CHUNKS; dx++) {
			for (int dz = -RADIUS_CHUNKS; dz <= RADIUS_CHUNKS; dz++) {
				int d = dx * dx + dz * dz;
				if (d <= RADIUS_CHUNKS * RADIUS_CHUNKS) {
					packed[n++] = d << 16 | (dx + RADIUS_CHUNKS) << 8 | (dz + RADIUS_CHUNKS);
				}
			}
		}
		packed = Arrays.copyOf(packed, n);
		Arrays.sort(packed);
		return packed;
	}

	/** Sections started so far, for diagnostics. */
	public long getStarted() {
		return started;
	}

	/**
	 * Render thread, once per frame, after vanilla collected the visible sections that need a build.
	 *
	 * @param visibleWaiting whether it found any
	 */
	public void onFrame(Minecraft mc, ClientLevel level, SectionUpdateTracker tracker, Vec3 camera, boolean visibleWaiting) {
		long now = System.nanoTime();
		if (now - lastPass < PASS_INTERVAL_NANOS) {
			return;
		}
		lastPass = now;
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled || !config.visibility.prebuildHiddenSections
			|| ModCompatDetector.getInstance().shouldYieldTerrainRendererToExternal()) {
			return;
		}
		updateSpeed(camera, now);
		SectionRenderDispatcher dispatcher = mc.levelRenderer.sectionRenderDispatcher();
		ViewArea viewArea = mc.levelRenderer.viewArea();
		if (visibleWaiting || fast || tracker == null || dispatcher == null || viewArea == null || !dispatcher.isQueueEmpty()) {
			return;
		}
		int camX = SectionPos.blockToSectionCoord(camera.x);
		int camZ = SectionPos.blockToSectionCoord(camera.z);
		long column = SectionPos.asLong(camX, 0, camZ);
		if (column != cameraColumn) {
			cameraColumn = column;
			cursor = 0;
			restUntil = 0L;
		}
		if (now < restUntil) {
			return;
		}
		int radius = Math.min(RADIUS_CHUNKS, viewArea.getViewDistance());
		for (int i = 0; i < MAX_COLUMNS_PER_PASS; i++) {
			if (cursor >= COLUMNS.length || COLUMNS[cursor] >> 16 > radius * radius) {
				cursor = 0;
				restUntil = now + REST_NANOS;
				return;
			}
			int packed = COLUMNS[cursor];
			int cx = camX + (packed >> 8 & 0xFF) - RADIUS_CHUNKS;
			int cz = camZ + (packed & 0xFF) - RADIUS_CHUNKS;
			if (startColumn(level, tracker, viewArea, cx, cz)) {
				// The column may have more; look at it again next pass.
				return;
			}
			cursor++;
		}
	}

	private boolean startColumn(ClientLevel level, SectionUpdateTracker tracker, ViewArea viewArea, int cx, int cz) {
		LevelChunk chunk = level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
		if (chunk == null) {
			return false;
		}
		LevelChunkSection[] sections = chunk.getSections();
		RenderRegionCache copies = null;
		int count = 0;
		for (int i = 0; i < sections.length && count < MAX_PER_PASS; i++) {
			if (sections[i].hasOnlyAir()) {
				continue;
			}
			long node = SectionPos.asLong(cx, level.getSectionYFromSectionIndex(i), cz);
			SectionRenderDispatcher.RenderSection section = ((ViewAreaAccessor) viewArea).butter$getRenderSection(node);
			if (section == null || section.getSectionNode() != node || section.getSectionMesh() != CompiledSectionMesh.UNCOMPILED) {
				continue;
			}
			SectionUpdateTracker.SectionDirtyState state = tracker.getDirtyState(node);
			// Not dirty while uncompiled: its build is already on the way.
			if (state == null || !state.isDirty() || !tracker.hasAllNeighbors(level, node)) {
				continue;
			}
			if (copies == null) {
				copies = new RenderRegionCache();
			}
			section.compileAsync(copies.createRegion(level, node));
			state.setNotDirty();
			count++;
		}
		started += count;
		return count > 0;
	}

	private void updateSpeed(Vec3 camera, long now) {
		if (speedFrom == null) {
			speedFrom = camera;
			speedSince = now;
			fast = true;
			return;
		}
		long elapsed = now - speedSince;
		if (elapsed >= SPEED_SAMPLE_NANOS) {
			double limit = MAX_SPEED * elapsed / 1.0e9;
			fast = camera.distanceToSqr(speedFrom) > limit * limit;
			speedFrom = camera;
			speedSince = now;
		}
	}
}
