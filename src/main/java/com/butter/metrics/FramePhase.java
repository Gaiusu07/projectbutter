package com.butter.metrics;

/**
 * Client frame phases timed during a benchmark, so frametime spikes can be attributed.
 *
 * <p>Top-level phases are sequential parts of {@code Minecraft.runTick} and don't overlap; the
 * frame time left over after them is reported as "other". Detail phases run inside one of the
 * top-level phases and are shown separately (they are not added to the top-level sum).
 * {@code hooked} phases are timed by a wrapper whose call count is reported, so a wrapper that
 * never fired can be told apart from a phase that takes no time.
 */
public enum FramePhase {
	PACKETS("Network packets", true, true),
	TASKS("Main thread tasks", true, true),
	TICK("Client tick", true, true),
	EXTRACT("Extraction (frame state)", true, true),
	RENDER("Render (CPU)", true, true),
	ACQUIRE("Swapchain: acquire", true, true),
	PRESENT("Swapchain: present", true, true),
	FPS_LIMIT("FPS limiter", true, true),

	TICK_GAME_RENDERER("  Tick: GameRenderer", false, true),
	TICK_GUI("  Tick: GUI", false, true),
	TICK_ENTITIES("  Tick: entities", false, true),
	TICK_BLOCK_ENTITIES("  Tick: block entities", false, true),
	TICK_SOUND("  Tick: sound/music", false, true),
	TICK_LEVEL("  Tick: ClientLevel.tick", false, true),
	TICK_ANIMATE("  Tick: animateTick (blocks)", false, true),
	TICK_PARTICLES("  Tick: particles", false, true),
	EXTRACT_LEVEL("  Extraction: LevelExtractor (total)", false, true),
	EXTRACT_GUI("  Extraction: HUD/GUI", false, true),
	RENDER_GUI("  Render: GUI (batched drawing)", false, true),
	EXTRACT_SECTION_REGIONS("  Extraction: copies of dirty sections", false, true),
	EXTRACT_FRUSTUM("  Extraction: applyFrustum", false, true),
	EXTRACT_BUTTER_FILTER("  Extraction: visibility filter (Butter)", false, true),
	EXTRACT_CHUNK_TRACKING("  Extraction: loaded/empty chunks (graph)", false, true),
	RENDER_LEVEL("  Render: LevelRenderer.render", false, true),
	RENDER_TERRAIN_PREPARE("  Render: terrain setup (Butter)", false, true),
	RENDER_TERRAIN_STAGE("  Render: mesh copies for upload (Butter)", false, true),
	EXTRACT_PARTICLES("  Extraction: particles", false, true),
	EXTRACT_ENVIRONMENT("  Extraction: weather/sky/border", false, true),
	ENTITY_EXTRACT("  Entity extraction", false, true),
	BLOCK_ENTITY_EXTRACT("  Block entity extraction", false, true),
	VISIBILITY("  Visibility (occlusion graph)", false, false),
	CHUNK_COMPILE("  compileSections", false, false),
	TERRAIN_UPLOAD("  Terrain upload (Butter)", false, true),
	BLOCK_ENTITY_SUBMIT("  Block entity submit", false, false),
	GC("  GC pauses (JVM)", false, false);

	public static final FramePhase[] VALUES = values();
	public static final int COUNT = VALUES.length;

	private final String label;
	private final boolean topLevel;
	private final boolean hooked;

	FramePhase(String label, boolean topLevel, boolean hooked) {
		this.label = label;
		this.topLevel = topLevel;
		this.hooked = hooked;
	}

	public String label() {
		return label;
	}

	public boolean isTopLevel() {
		return topLevel;
	}

	public boolean isHooked() {
		return hooked;
	}
}
