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
	PACKETS("Pacotes de rede", true, true),
	TASKS("Tarefas da thread principal", true, true),
	TICK("Tick do cliente", true, true),
	EXTRACT("Extração (estado do frame)", true, true),
	RENDER("Render (CPU)", true, true),
	ACQUIRE("Swapchain: acquire", true, true),
	PRESENT("Swapchain: present", true, true),
	FPS_LIMIT("Limitador de FPS", true, true),

	TICK_GAME_RENDERER("  Tick: GameRenderer", false, true),
	TICK_GUI("  Tick: GUI", false, true),
	TICK_ENTITIES("  Tick: entidades", false, true),
	TICK_BLOCK_ENTITIES("  Tick: block entities", false, true),
	TICK_SOUND("  Tick: som/música", false, true),
	TICK_LEVEL("  Tick: ClientLevel.tick", false, true),
	TICK_ANIMATE("  Tick: animateTick (blocos)", false, true),
	TICK_PARTICLES("  Tick: partículas", false, true),
	EXTRACT_LEVEL("  Extração: LevelExtractor (total)", false, true),
	EXTRACT_GUI("  Extração: HUD/GUI", false, true),
	RENDER_GUI("  Render: GUI (desenho em lote)", false, true),
	EXTRACT_SECTION_REGIONS("  Extração: cópia de seções sujas", false, true),
	EXTRACT_FRUSTUM("  Extração: applyFrustum", false, true),
	EXTRACT_BUTTER_FILTER("  Extração: filtro de visibilidade (Butter)", false, true),
	EXTRACT_CHUNK_TRACKING("  Extração: chunks carregadas/vazias (grafo)", false, true),
	RENDER_LEVEL("  Render: LevelRenderer.render", false, true),
	RENDER_TERRAIN_PREPARE("  Render: preparo do terreno (Butter)", false, true),
	RENDER_TERRAIN_STAGE("  Render: cópia de malhas para upload (Butter)", false, true),
	EXTRACT_PARTICLES("  Extração: partículas", false, true),
	EXTRACT_ENVIRONMENT("  Extração: clima/céu/borda", false, true),
	ENTITY_EXTRACT("  Extração de entidades", false, true),
	BLOCK_ENTITY_EXTRACT("  Extração de block entities", false, true),
	VISIBILITY("  Visibilidade (grafo de oclusão)", false, false),
	CHUNK_COMPILE("  compileSections", false, false),
	TERRAIN_UPLOAD("  Upload de terreno (Butter)", false, true),
	BLOCK_ENTITY_SUBMIT("  Submit de block entities", false, false),
	GC("  Pausas de GC (JVM)", false, false);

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
