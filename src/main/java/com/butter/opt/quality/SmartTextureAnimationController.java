package com.butter.opt.quality;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.learning.WorldPatternLearner;
import com.butter.metrics.ButterDiagnostics;
import com.butter.opt.modpack.ModCompatDetector;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * SpriteUtil-inspired animated texture controller for {@link TextureAtlas#LOCATION_BLOCKS}.
 * Tracks which animated sprites actually belong to compiled and currently visible chunk
 * sections, plus a small immediate camera-neighborhood check, suspending off-screen frame
 * advances and mipmap uploads without interfering with entity/GUI/mod atlases.
 */
public final class SmartTextureAnimationController {
	private static final SmartTextureAnimationController INSTANCE = new SmartTextureAnimationController();
	private static final long VISIBLE_TTL_TICKS = 45L;
	private static final int MAX_TRACKED_SECTIONS = 8192;
	private static final int MAX_SEEN_CACHE_SIZE = 256;

	private final Map<SpriteContents.AnimationState, Identifier> stateToSpriteId =
		Collections.synchronizedMap(new WeakHashMap<>());
	private final Object sectionMapLock = new Object();
	/**
	 * The client tick a sprite was last seen in. One per sprite for the whole session (sections keep direct
	 * references), so it is reset, never replaced.
	 */
	private static final class SpriteMark {
		static final long NEVER = -1_000_000L;
		volatile long tick = NEVER;

		void mark(long now) {
			if (tick != now) {
				tick = now;
			}
		}
	}

	/** Animated sprites of one section, and the client tick they were last marked active in (render thread). */
	private static final class SectionSprites {
		final SpriteMark[] sprites;
		long markedTick = -1L;

		SectionSprites(SpriteMark[] sprites) {
			this.sprites = sprites;
		}
	}

	private final Long2ObjectOpenHashMap<SectionSprites> animatedSpritesBySection =
		new Long2ObjectOpenHashMap<>(512);
	private volatile boolean hasAnimatedSections = false;
	private volatile long lastMarkedTick = -1L;
	private final ConcurrentHashMap<Identifier, SpriteMark> spriteMarks =
		new ConcurrentHashMap<>(128);
	private final ConcurrentHashMap<String, Long> recentlyVisibleNearKeys =
		new ConcurrentHashMap<>(64);
	private final ThreadLocal<Boolean> inBlocksAtlasCycle = ThreadLocal.withInitial(() -> Boolean.FALSE);

	private final AtomicLong clientTicks = new AtomicLong(0L);
	private final AtomicLong skippedAnimations = new AtomicLong(0L);
	private final AtomicBoolean fallbackTripped = new AtomicBoolean(false);
	private int nearProbeCursor = 0;

	private SmartTextureAnimationController() {
	}

	public static SmartTextureAnimationController getInstance() {
		return INSTANCE;
	}

	public boolean isEnabled() {
		if (fallbackTripped.get() || ModCompatDetector.getInstance().shouldYieldHudUiAndRedundantUploads()) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		return config.general.modEnabled && config.quality.smartTextureAnimationCulling;
	}

	public void beginAtlasCycle(Identifier atlasLocation) {
		inBlocksAtlasCycle.set(TextureAtlas.LOCATION_BLOCKS.equals(atlasLocation));
	}

	public void endAtlasCycle() {
		inBlocksAtlasCycle.set(Boolean.FALSE);
	}

	public void registerAnimationState(SpriteContents.AnimationState state, Identifier spriteId) {
		if (state != null && spriteId != null) {
			stateToSpriteId.put(state, spriteId);
		}
	}

	public void unregisterAnimationState(SpriteContents.AnimationState state) {
		if (state != null) {
			stateToSpriteId.remove(state);
		}
	}

	/**
	 * Registers animated block/fluid sprite IDs found in a compiled subchunk section.
	 */
	public void registerSectionAnimatedSprites(long sectionNode, Identifier[] sprites) {
		if (sprites == null || sprites.length == 0) {
			if (!hasAnimatedSections) {
				return;
			}
			synchronized (sectionMapLock) {
				animatedSpritesBySection.remove(sectionNode);
				hasAnimatedSections = !animatedSpritesBySection.isEmpty();
			}
			return;
		}
		long tick = clientTicks.get();
		SpriteMark[] marks = new SpriteMark[sprites.length];
		int count = 0;
		for (Identifier id : sprites) {
			if (id != null) {
				SpriteMark mark = spriteMarks.computeIfAbsent(id, ignored -> new SpriteMark());
				mark.mark(tick);
				marks[count++] = mark;
			}
		}
		if (count != marks.length) {
			marks = Arrays.copyOf(marks, count);
		}
		synchronized (sectionMapLock) {
			if (animatedSpritesBySection.size() >= MAX_TRACKED_SECTIONS) {
				animatedSpritesBySection.clear();
			}
			animatedSpritesBySection.put(sectionNode, new SectionSprites(marks));
			hasAnimatedSections = true;
		}
	}

	public void removeSection(long sectionNode) {
		synchronized (sectionMapLock) {
			animatedSpritesBySection.remove(sectionNode);
			hasAnimatedSections = !animatedSpritesBySection.isEmpty();
		}
	}

	/**
	 * Marks animated sprites inside a currently visible section as active for this frame.
	 *
	 * @return {@code true} if the section contains one or more animated sprites
	 */
	/** This section's animated sprites, or null; kept by Butter's render regions so drawing needs no lookup. */
	public Object entryFor(long sectionNode) {
		synchronized (sectionMapLock) {
			return animatedSpritesBySection.get(sectionNode);
		}
	}

	/** {@link #markVisibleSection} for an entry from {@link #entryFor}: no map lookup, no lock. */
	public boolean markEntry(Object entry) {
		if (!hasAnimatedSections || !(entry instanceof SectionSprites sprites) || sprites.sprites.length == 0) {
			return false;
		}
		long tick = clientTicks.get();
		if (sprites.markedTick == tick) {
			return true;
		}
		sprites.markedTick = tick;
		for (SpriteMark mark : sprites.sprites) {
			mark.mark(tick);
		}
		return true;
	}

	public boolean markVisibleSection(long sectionNode) {
		if (!hasAnimatedSections) {
			return false;
		}
		SectionSprites entry;
		synchronized (sectionMapLock) {
			entry = animatedSpritesBySection.get(sectionNode);
		}
		if (entry == null || entry.sprites.length == 0) {
			return false;
		}
		// Marks last a whole client tick: later frames of the same tick only report the section.
		long tick = clientTicks.get();
		if (entry.markedTick == tick) {
			return true;
		}
		entry.markedTick = tick;
		for (SpriteMark mark : entry.sprites) {
			mark.mark(tick);
		}
		return true;
	}

	/**
	 * Marks animated sprites present in any currently visible render section when using
	 * Minecraft's native {@code SectionUberBuffers} draw path, rate-limited to once per
	 * client tick with zero {@code Long} boxing.
	 */
	public void markVisibleSections(java.util.List<net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection> visibleSections) {
		if (!hasAnimatedSections || visibleSections == null || visibleSections.isEmpty() || !isEnabled()) {
			return;
		}
		long tick = clientTicks.get();
		if (tick == lastMarkedTick) {
			return;
		}
		lastMarkedTick = tick;

		synchronized (sectionMapLock) {
			if (animatedSpritesBySection.isEmpty()) {
				hasAnimatedSections = false;
				return;
			}
			for (int i = 0, n = visibleSections.size(); i < n; i++) {
				net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection sec = visibleSections.get(i);
				if (sec == null) {
					continue;
				}
				SectionSprites entry = animatedSpritesBySection.get(sec.getSectionNode());
				if (entry == null) {
					continue;
				}
				entry.markedTick = tick;
				for (SpriteMark mark : entry.sprites) {
					mark.mark(tick);
				}
			}
		}
	}

	/**
	 * Performs a lightweight local probe around the camera (no long raycasts) and expires stale
	 * sprite visibility timestamps.
	 */
	public void onClientTick(Minecraft mc) {
		long tick = clientTicks.incrementAndGet();
		if (!isEnabled() || mc == null || mc.level == null || mc.gameRenderer == null) {
			return;
		}
		try {
			Camera camera = mc.gameRenderer.mainCamera();
			Vec3 camPos = camera != null ? camera.position() : null;
			if (camPos == null) {
				return;
			}

			ClientLevel level = mc.level;
			BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
			int camBx = (int) Math.floor(camPos.x);
			int camBy = (int) Math.floor(camPos.y);
			int camBz = (int) Math.floor(camPos.z);

			for (int i = 0; i < 9; i++) {
				int idx = (nearProbeCursor + i) % 27;
				int ox = (idx % 3 - 1) * 2;
				int oy = ((idx / 3) % 3 - 1) * 2;
				int oz = ((idx / 9) % 3 - 1) * 2;
				probe.set(camBx + ox, camBy + oy, camBz + oz);
				recordIfInterestingNear(level.getBlockState(probe), tick);
			}
			nearProbeCursor = (nearProbeCursor + 9) % 27;

			if ((tick & 0x3FL) == 0L) {
				long expireBefore = tick - VISIBLE_TTL_TICKS;
				recentlyVisibleNearKeys.entrySet().removeIf(e -> e.getValue() < expireBefore);
			}
		} catch (Throwable t) {
			tripFallback("onClientTick", t);
		}
	}

	/**
	 * Decides whether a block-atlas {@link SpriteContents.AnimationState} should advance this tick.
	 */
	public boolean shouldTickAnimation(SpriteContents.AnimationState state) {
		if (state == null || !isEnabled() || !Boolean.TRUE.equals(inBlocksAtlasCycle.get())) {
			return true;
		}
		try {
			Identifier spriteId = stateToSpriteId.get(state);
			if (spriteId == null) {
				return true;
			}

			long tick = clientTicks.get();
			if (tick <= 40L) {
				return true;
			}
			SpriteMark mark = spriteMarks.get(spriteId);
			if (mark != null && (tick - mark.tick) <= VISIBLE_TTL_TICKS) {
				return true;
			}
			if (isSpriteRecentlyNear(spriteId, tick)) {
				return true;
			}

			int divisor = WorldPatternLearner.getInstance()
				.getActiveAdjustments()
				.resolveOffscreenAnimationDivisor(ButterConfigManager.get().quality.offscreenAnimationDivisor);
			if (divisor == 1) {
				return true;
			}
			if (divisor <= 0) {
				skippedAnimations.incrementAndGet();
				ButterDiagnostics.getInstance().recordSkippedAnimatedSprite();
				return false;
			}
			boolean allow = (tick % divisor) == 0L;
			if (!allow) {
				skippedAnimations.incrementAndGet();
				ButterDiagnostics.getInstance().recordSkippedAnimatedSprite();
			}
			return allow;
		} catch (Throwable t) {
			tripFallback("shouldTickAnimation", t);
			return true;
		}
	}

	public void clearSpriteBindings() {
		stateToSpriteId.clear();
		spriteMarks.values().forEach(mark -> mark.tick = SpriteMark.NEVER);
		synchronized (sectionMapLock) {
			animatedSpritesBySection.clear();
			hasAnimatedSections = false;
		}
		lastMarkedTick = -1L;
		recentlyVisibleNearKeys.clear();
	}

	public void reset() {
		spriteMarks.values().forEach(mark -> mark.tick = SpriteMark.NEVER);
		synchronized (sectionMapLock) {
			animatedSpritesBySection.clear();
			hasAnimatedSections = false;
		}
		lastMarkedTick = -1L;
		recentlyVisibleNearKeys.clear();
		clientTicks.set(0L);
		inBlocksAtlasCycle.set(Boolean.FALSE);
		fallbackTripped.set(false);
	}

	public long getSkippedAnimations() {
		return skippedAnimations.get();
	}

	public void tripFallback(String context, Throwable t) {
		if (fallbackTripped.compareAndSet(false, true)) {
			ButterClientMod.LOGGER.warn(
				"[Butter] SmartTextureAnimationController fallback activated in {} ({}); resuming full animation.",
				context,
				t != null ? t.getClass().getSimpleName() : "unknown",
				t
			);
		}
	}

	private void recordIfInterestingNear(BlockState state, long tick) {
		if (state == null || state.isAir()) {
			return;
		}
		if (recentlyVisibleNearKeys.size() > MAX_SEEN_CACHE_SIZE) {
			long expireBefore = tick - VISIBLE_TTL_TICKS;
			recentlyVisibleNearKeys.entrySet().removeIf(e -> e.getValue() < expireBefore);
		}
		Identifier blockKey = BuiltInRegistries.BLOCK.getKey(state.getBlock());
		if (blockKey != null) {
			recentlyVisibleNearKeys.put(blockKey.getPath(), tick);
		}
		FluidState fluidState = state.getFluidState();
		if (!fluidState.isEmpty()) {
			Identifier fluidKey = BuiltInRegistries.FLUID.getKey(fluidState.getType());
			if (fluidKey != null) {
				recentlyVisibleNearKeys.put(fluidKey.getPath(), tick);
			}
		}
	}

	private boolean isSpriteRecentlyNear(Identifier spriteId, long tick) {
		if (recentlyVisibleNearKeys.isEmpty()) {
			return false;
		}
		String path = spriteId.getPath();
		if (path.startsWith("block/")) {
			path = path.substring("block/".length());
		}
		String normalized = stripAnimationSuffix(path);
		Long seenTick = recentlyVisibleNearKeys.get(normalized);
		if (seenTick != null && (tick - seenTick) <= VISIBLE_TTL_TICKS) {
			return true;
		}
		for (Map.Entry<String, Long> entry : recentlyVisibleNearKeys.entrySet()) {
			if ((tick - entry.getValue()) > VISIBLE_TTL_TICKS) {
				continue;
			}
			String key = entry.getKey();
			if (normalized.equals(key) || normalized.contains(key) || key.contains(normalized)) {
				return true;
			}
		}
		return false;
	}

	private static String stripAnimationSuffix(String path) {
		String[] suffixes = {"_still", "_flow", "_overlay", "_lit", "_on", "_active", "_front", "_side", "_top"};
		for (String suffix : suffixes) {
			if (path.endsWith(suffix) && path.length() > suffix.length()) {
				return path.substring(0, path.length() - suffix.length());
			}
		}
		return path;
	}
}
