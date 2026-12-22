package com.butter.ui;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.config.ButterProfile;
import com.butter.config.FpsHudMode;
import com.butter.config.FpsHudPosition;
import com.butter.config.LearningAggressiveness;
import com.butter.learning.WorldPatternLearner;
import com.butter.metrics.ButterDiagnostics;
import com.butter.metrics.ButterMetrics;
import com.butter.opt.chunk.ConnectedFaceOcclusionCuller;
import com.butter.opt.chunk.mesh.ButterTerrainMesher;
import com.butter.opt.chunk.vertex.ButterVertexFormat;
import com.butter.opt.modpack.ModCompatDetector;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.MacosUtil;
import com.mojang.blaze3d.platform.Monitor;
import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.blaze3d.platform.Window;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.TextureFilteringMethod;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Modern native Minecraft configuration screen for Butter with a Warm Obsidian & Golden Butter
 * theme, left navigation sidebar, live cross-tab search bar, per-option reset controls,
 * quick profiles, integrated Vanilla Video Settings, and a live FPS/frametime monitor.
 */
public class ButterConfigScreen extends Screen {
	private static final int HEADER_HEIGHT = 44;
	private static final int FOOTER_HEIGHT = 38;
	private static final int TAB_BUTTON_HEIGHT = 22;
	private static final int ROW_HEIGHT = 28;
	private static final int SIDEBAR_THRESHOLD_WIDTH = 560;

	// Dark theme: Warm Obsidian & Golden Butter
	private static final int DARK_BG_TOP = 0xD20C0E14;
	private static final int DARK_BG_BOTTOM = 0xE2161411;
	private static final int DARK_HEADER_BG = 0xEA12131A;
	private static final int DARK_SIDEBAR_BG = 0xD813151D;
	private static final int DARK_LIST_BG = 0xA80E1016;
	private static final int DARK_FOOTER_BG = 0xEA12131A;
	private static final int DARK_CARD_BG = 0xCC1A1C25;
	private static final int DARK_CARD_HOVER = 0xE6232633;
	private static final int DARK_CARD_BORDER = 0xFF2B2E3C;
	private static final int DARK_CARD_BORDER_HOVER = 0xFF7D632A;
	private static final int DARK_TEXT_PRIMARY = 0xFFFFF8E7;
	private static final int DARK_TEXT_MUTED = 0xFFA6A39A;
	private static final int DARK_DIVIDER = 0xFF262936;

	// Light theme: Warm Butter Cream & Honey Gold
	private static final int LIGHT_BG_TOP = 0xD8F5EEDD;
	private static final int LIGHT_BG_BOTTOM = 0xE6EDE2C8;
	private static final int LIGHT_HEADER_BG = 0xF2FAF5E8;
	private static final int LIGHT_SIDEBAR_BG = 0xE8F3EBDC;
	private static final int LIGHT_LIST_BG = 0xC8F7F2E4;
	private static final int LIGHT_FOOTER_BG = 0xF2FAF5E8;
	private static final int LIGHT_CARD_BG = 0xECFFFDF7;
	private static final int LIGHT_CARD_HOVER = 0xF8FFF9EB;
	private static final int LIGHT_CARD_BORDER = 0xFFD8CAA8;
	private static final int LIGHT_CARD_BORDER_HOVER = 0xFFC98F14;
	private static final int LIGHT_TEXT_PRIMARY = 0xFF1E1912;
	private static final int LIGHT_TEXT_MUTED = 0xFF6B6253;
	private static final int LIGHT_DIVIDER = 0xFFD8CAA8;

	private static final int COLOR_BUTTER_GOLD = 0xFFF5C542;
	private static final int COLOR_BUTTER_GOLD_BRIGHT = 0xFFFFDF7A;
	private static final int COLOR_BUTTER_GOLD_DIM = 0x77F5C542;
	private static final int COLOR_BUTTER_GOLD_TINT = 0x2DF5C542;
	private static final int COLOR_TOGGLE_ON = 0xFF2E9E5B;
	private static final int COLOR_TOGGLE_OFF = 0xFF2B2E3A;

	private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");

	private final Screen parent;
	private final ButterConfig defaults = ButterConfig.createDefault();
	private final String modVersionLabel;
	private ButterConfig draft;
	private Tab activeTab = Tab.GENERAL;
	/** While filling the Advanced tab: the General rows shown are the technical ones (diagnostics, overhead). */
	private boolean generalTechnical;
	private OptionsList optionsList;
	private Component statusMessage = Component.empty();
	private long statusExpiresAtMs = 0L;

	private EditBox searchBox;
	private ButterActionButton clearSearchButton;
	private ButterThemeToggleButton themeToggleButton;
	private String searchQuery = "";
	private int lastSearchMatchCount = 0;
	private boolean suppressSearchResponder = false;

	private boolean usingSidebar = true;
	private int sidebarWidth = 148;
	private int listTop = HEADER_HEIGHT;
	private int searchFrameX;
	private int searchFrameY;
	private int searchFrameW;
	private int searchFrameH = 20;

	private boolean capturedInitialVideoState = false;
	private int oldMipmapLevels = 4;
	private int oldMaxAnisotropyBit = 0;
	private TextureFilteringMethod oldTextureFiltering;
	private Monitor fullscreenModeMonitor;
	private AbstractWidget maxAnisotropyWidget;

	public ButterConfigScreen(Screen parent) {
		super(Component.translatable("butter.ui.title"));
		this.parent = parent;
		this.draft = ButterConfigManager.get().copy();
		this.modVersionLabel = FabricLoader.getInstance()
			.getModContainer("butter")
			.map(c -> "v" + c.getMetadata().getVersion().getFriendlyString())
			.orElse("");
	}

	@Override
	protected void init() {
		clearWidgets();
		this.maxAnisotropyWidget = null;

		if (!capturedInitialVideoState && this.minecraft != null) {
			Options opts = this.minecraft.options;
			this.oldMipmapLevels = opts.mipmapLevels().get();
			this.oldMaxAnisotropyBit = opts.maxAnisotropyBit().get();
			this.oldTextureFiltering = opts.textureFiltering().get();
			this.capturedInitialVideoState = true;
		}

		this.usingSidebar = this.width >= SIDEBAR_THRESHOLD_WIDTH;
		this.sidebarWidth = this.usingSidebar ? Math.min(152, Math.max(122, this.width / 4)) : 0;

		int fpsBoxW = 104;
		int themeBtnSize = 20;
		int themeBtnX = this.width - fpsBoxW - 10 - 6 - themeBtnSize;
		int themeBtnY = (HEADER_HEIGHT - themeBtnSize) / 2;
		int monitorLeft = themeBtnX - 8;
		int titleWidth = this.font.width(this.title);
		Component profileSub = Component.translatable(
			"butter.ui.subtitle.profile",
			draft.general.profile.getDisplayNameComponent()
		);
		int subWidth = this.font.width(profileSub) + (modVersionLabel.isEmpty() ? 0 : this.font.width(modVersionLabel) + 8);
		int headerLeftEnd = 38 + Math.max(titleWidth, subWidth) + 12;

		boolean searchInHeader = (monitorLeft - headerLeftEnd) >= 116;
		int contentX = this.sidebarWidth;
		int contentWidth = Math.max(120, this.width - this.sidebarWidth);

		if (searchInHeader) {
			this.searchFrameW = Math.min(220, monitorLeft - headerLeftEnd);
			this.searchFrameX = monitorLeft - this.searchFrameW;
			this.searchFrameY = (HEADER_HEIGHT - this.searchFrameH) / 2;
		} else {
			this.searchFrameW = Math.min(280, Math.max(120, contentWidth - 20));
			this.searchFrameX = contentX + (contentWidth - this.searchFrameW) / 2;
			this.searchFrameY = HEADER_HEIGHT + 6;
		}

		this.themeToggleButton = new ButterThemeToggleButton(themeBtnX, themeBtnY, themeBtnSize, themeBtnSize);
		addRenderableWidget(this.themeToggleButton);

		int editX = this.searchFrameX + 20;
		int editW = Math.max(40, this.searchFrameW - 40);
		this.searchBox = new EditBox(
			this.font,
			editX,
			this.searchFrameY + 6,
			editW,
			12,
			Component.translatable("butter.ui.search.placeholder")
		);
		this.searchBox.setBordered(false);
		this.searchBox.setMaxLength(80);
		this.searchBox.setTextColor(0xFFFFFFFF);
		this.searchBox.setTextShadow(true);
		this.searchBox.setHint(
			Component.translatable("butter.ui.search.placeholder").withStyle(ChatFormatting.GRAY)
		);
		this.suppressSearchResponder = true;
		this.searchBox.setValue(this.searchQuery);
		this.suppressSearchResponder = false;
		this.searchBox.setResponder(this::onSearchChanged);
		addRenderableWidget(this.searchBox);

		this.clearSearchButton = new ButterActionButton(
			this.searchFrameX + this.searchFrameW - 18,
			this.searchFrameY + 2,
			16,
			16,
			Component.literal("x").withStyle(ChatFormatting.WHITE),
			btn -> {
				if (this.searchBox != null) {
					this.searchBox.setValue("");
					this.setFocused(this.searchBox);
					this.searchBox.setFocused(true);
				}
			},
			Tooltip.create(Component.translatable("butter.ui.search.clear")),
			false,
			true
		);
		this.clearSearchButton.visible = !this.searchQuery.isBlank();
		addRenderableWidget(this.clearSearchButton);

		Tab[] tabs = Tab.SHOWN;
		int tabCount = tabs.length;
		if (this.usingSidebar) {
			int navStartY = HEADER_HEIGHT + 8;
			int tabGap = 3;
			int availH = Math.max(60, this.height - FOOTER_HEIGHT - navStartY - 8);
			int tabH = Math.max(16, Math.min(TAB_BUTTON_HEIGHT, (availH - (tabCount - 1) * tabGap) / tabCount));
			int tabW = this.sidebarWidth - 14;
			for (int i = 0; i < tabCount; i++) {
				addTabButton(tabs[i], 7, navStartY + i * (tabH + tabGap), tabW, tabH);
			}
			this.listTop = searchInHeader ? HEADER_HEIGHT : (this.searchFrameY + this.searchFrameH + 6);
		} else {
			int tabStartY = searchInHeader ? (HEADER_HEIGHT + 6) : (this.searchFrameY + this.searchFrameH + 6);
			int tabGap = 4;
			int topRowCount = (tabCount + 1) / 2;
			int bottomRowCount = tabCount - topRowCount;
			int rowWidth = Math.min(this.width - 20, 520);
			int tabWidth = (rowWidth - (topRowCount - 1) * tabGap) / topRowCount;
			int topStartX = (this.width - (tabWidth * topRowCount + tabGap * (topRowCount - 1))) / 2;
			for (int i = 0; i < topRowCount; i++) {
				addTabButton(tabs[i], topStartX + i * (tabWidth + tabGap), tabStartY, tabWidth, 20);
			}
			int bottomStartX = (this.width - (tabWidth * bottomRowCount + tabGap * (bottomRowCount - 1))) / 2;
			for (int i = 0; i < bottomRowCount; i++) {
				addTabButton(tabs[topRowCount + i], bottomStartX + i * (tabWidth + tabGap), tabStartY + 23, tabWidth, 20);
			}
			this.listTop = tabStartY + 48;
		}

		int listHeight = Math.max(60, this.height - FOOTER_HEIGHT - this.listTop);
		this.optionsList = new OptionsList(this.minecraft, contentWidth, listHeight, this.listTop, ROW_HEIGHT);
		this.optionsList.updateSizeAndPosition(contentWidth, listHeight, contentX, this.listTop);
		refreshOptionList();
		addRenderableWidget(this.optionsList);

		int footerY = this.height - FOOTER_HEIGHT + 9;
		int footerGap = 6;
		int applyWidth = 86;
		int resetAllWidth = 116;
		int vanillaWidth = 130;
		int closeWidth = 76;
		int totalFooterWidth = applyWidth + resetAllWidth + vanillaWidth + closeWidth + footerGap * 3;
		int footerX = Math.max(6, contentX + (contentWidth - totalFooterWidth) / 2);

		addRenderableWidget(new ButterActionButton(
			footerX,
			footerY,
			applyWidth,
			20,
			Component.translatable("butter.ui.button.apply"),
			btn -> applyChanges(),
			Tooltip.create(Component.translatable("butter.ui.button.apply.tooltip")),
			true
		));

		addRenderableWidget(new ButterActionButton(
			footerX + applyWidth + footerGap,
			footerY,
			resetAllWidth,
			20,
			Component.translatable("butter.ui.button.restore"),
			btn -> restoreAllDefaults(),
			Tooltip.create(Component.translatable("butter.ui.button.restore.tooltip")),
			false
		));

		addRenderableWidget(new ButterActionButton(
			footerX + applyWidth + footerGap * 2 + resetAllWidth,
			footerY,
			vanillaWidth,
			20,
			Component.translatable("butter.ui.button.vanilla_video"),
			btn -> openVanillaVideoSettings(),
			Tooltip.create(Component.translatable("butter.ui.button.vanilla_video.tooltip")),
			false
		));

		addRenderableWidget(new ButterActionButton(
			footerX + applyWidth + footerGap * 3 + resetAllWidth + vanillaWidth,
			footerY,
			closeWidth,
			20,
			Component.translatable("butter.ui.button.close"),
			btn -> onClose(),
			Tooltip.create(Component.translatable("butter.ui.button.close.tooltip")),
			false
		));
	}

	private void onSearchChanged(String raw) {
		if (suppressSearchResponder) {
			return;
		}
		this.searchQuery = raw != null ? raw : "";
		if (this.clearSearchButton != null) {
			this.clearSearchButton.visible = !this.searchQuery.isBlank();
		}
		refreshOptionList();
	}

	private void refreshOptionList() {
		if (this.optionsList == null) {
			return;
		}
		this.maxAnisotropyWidget = null;
		this.optionsList.clearAll();

		String normalized = normalizeSearch(this.searchQuery);
		if (normalized.isEmpty()) {
			this.lastSearchMatchCount = 0;
			populateTabRows(this.activeTab, this.optionsList::addRow);
			return;
		}

		String[] tokens = normalized.split("\\s+");
		int totalMatches = 0;
		for (Tab tab : Tab.values()) {
			if (tab == Tab.ADVANCED) {
				continue;
			}
			List<OptionRow> candidates = new ArrayList<>();
			populateTabRows(tab, candidates::add);
			if (tab == Tab.GENERAL) {
				this.generalTechnical = true;
				try {
					populateTabRows(tab, candidates::add);
				} finally {
					this.generalTechnical = false;
				}
			}
			List<OptionRow> matched = new ArrayList<>();

			for (OptionRow row : candidates) {
				if (row instanceof VanillaPairOptionRow pair) {
					if (pair.left != null && matchesTokens(normalizeSearch(pair.left.getMessage().getString()), tokens)) {
						matched.add(new VanillaSingleOptionRow(pair.left));
					}
					if (pair.right != null && matchesTokens(normalizeSearch(pair.right.getMessage().getString()), tokens)) {
						matched.add(new VanillaSingleOptionRow(pair.right));
					}
				} else if (row.isSearchable() && matchesTokens(row.getSearchText(), tokens)) {
					matched.add(row);
				}
			}

			if (!matched.isEmpty()) {
				this.optionsList.addRow(new SectionHeaderRow(
					Component.translatable(
						"butter.ui.search.tab_header",
						Component.translatable(tab.titleKey),
						Integer.toString(matched.size())
					)
				));
				for (OptionRow m : matched) {
					this.optionsList.addRow(m);
				}
				totalMatches += matched.size();
			}
		}

		this.lastSearchMatchCount = totalMatches;
		if (totalMatches == 0) {
			this.optionsList.addRow(new EmptySearchRow(this.searchQuery.trim()));
		}
	}

	private static boolean matchesTokens(String haystack, String[] tokens) {
		if (haystack == null || haystack.isEmpty()) {
			return false;
		}
		for (String token : tokens) {
			if (!token.isEmpty() && !haystack.contains(token)) {
				return false;
			}
		}
		return true;
	}

	private static String normalizeSearch(String raw) {
		if (raw == null || raw.isBlank()) {
			return "";
		}
		String decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD);
		return COMBINING_MARKS.matcher(decomposed).replaceAll("").toLowerCase(Locale.ROOT).trim();
	}

	private static String searchableText(String... keys) {
		StringBuilder sb = new StringBuilder(96);
		for (String key : keys) {
			if (key == null || key.isEmpty()) {
				continue;
			}
			if (sb.length() > 0) {
				sb.append(' ');
			}
			sb.append(normalizeSearch(Component.translatable(key).getString()));
		}
		return sb.toString();
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		if (event.hasControlDown() && event.key() == InputConstants.KEY_F && this.searchBox != null) {
			this.setFocused(this.searchBox);
			this.searchBox.setFocused(true);
			return true;
		}
		if (event.isEscape() && this.searchBox != null && !this.searchQuery.isEmpty()) {
			this.searchBox.setValue("");
			return true;
		}
		return super.keyPressed(event);
	}

	private void openVanillaVideoSettings() {
		if (this.minecraft != null) {
			commitVanillaVideoChanges();
			this.minecraft.gui.setScreen(new VideoSettingsScreen(this, this.minecraft, this.minecraft.options));
		}
	}

	private void addTabButton(Tab tab, int x, int y, int width, int height) {
		boolean isActive = (tab == activeTab) && this.searchQuery.isBlank();
		ButterTabButton tabButton = new ButterTabButton(
			x,
			y,
			width,
			height,
			Component.translatable(tab.titleKey),
			btn -> {
				this.activeTab = tab;
				if (!this.searchQuery.isEmpty()) {
					this.searchQuery = "";
				}
				this.init();
			},
			Tooltip.create(Component.translatable(tab.tooltipKey)),
			isActive
		);
		addRenderableWidget(tabButton);
	}

	private void populateTabRows(Tab tab, Consumer<OptionRow> sink) {
		switch (tab) {
			case GENERAL -> {
				if (this.generalTechnical == false) {
					sink.accept(new ProfileRow());
				}
				if (this.generalTechnical == false) {
					sink.accept(new ModCompatStatusRow());
				}
				if (this.generalTechnical == true) {
					sink.accept(boolOption(
						"butter.option.avoid_duplicate_mod_work",
						"butter.option.avoid_duplicate_mod_work.tooltip",
						() -> draft.general.avoidDuplicateModWork,
						v -> draft.general.avoidDuplicateModWork = v,
						defaults.general.avoidDuplicateModWork
					));
				}
				if (this.generalTechnical == true) {
					sink.accept(boolOption(
						"butter.option.low_overhead_mode",
						"butter.option.low_overhead_mode.tooltip",
						() -> draft.general.lowOverheadMode,
						v -> draft.general.lowOverheadMode = v,
						defaults.general.lowOverheadMode
					));
				}
				if (this.generalTechnical == true) {
					sink.accept(boolOption(
						"butter.option.debug_logging",
						"butter.option.debug_logging.tooltip",
						() -> draft.general.debugLogging,
						v -> draft.general.debugLogging = v,
						defaults.general.debugLogging
					));
				}
				if (this.generalTechnical == true) {
					sink.accept(boolOption(
						"butter.option.bench_allocation_profiling",
						"butter.option.bench_allocation_profiling.tooltip",
						() -> draft.general.benchAllocationProfiling,
						v -> draft.general.benchAllocationProfiling = v,
						defaults.general.benchAllocationProfiling
					));
				}
				if (this.generalTechnical == true) {
					sink.accept(boolOption(
						"butter.option.world_allocation_report",
						"butter.option.world_allocation_report.tooltip",
						() -> draft.general.worldAllocationReport,
						v -> draft.general.worldAllocationReport = v,
						defaults.general.worldAllocationReport
					));
				}
				if (this.generalTechnical) {
					sink.accept(boolOption(
						"butter.option.diagnostics",
						"butter.option.diagnostics.tooltip",
						() -> draft.general.diagnostics,
						v -> draft.general.diagnostics = v,
						defaults.general.diagnostics
					));
				}
				if (this.generalTechnical == false) {
					sink.accept(boolOption(
						"butter.option.auto_rollback",
						"butter.option.auto_rollback.tooltip",
						() -> draft.general.autoRollbackOnRegression,
						v -> draft.general.autoRollbackOnRegression = v,
						defaults.general.autoRollbackOnRegression
					));
				}
				if (this.generalTechnical == true) {
					sink.accept(boolOption(
						"butter.option.limit_log_spam",
						"butter.option.limit_log_spam.tooltip",
						() -> draft.general.limitLogSpam,
						v -> draft.general.limitLogSpam = v,
						defaults.general.limitLogSpam
					));
				}
				if (this.generalTechnical) {
					sink.accept(boolOption(
						"butter.option.release_old_world",
						"butter.option.release_old_world.tooltip",
						() -> draft.general.releaseOldWorld,
						v -> draft.general.releaseOldWorld = v,
						defaults.general.releaseOldWorld
					));
					sink.accept(boolOption(
						"butter.option.shared_light_maps",
						"butter.option.shared_light_maps.tooltip",
						() -> draft.general.sharedLightMaps,
						v -> draft.general.sharedLightMaps = v,
						defaults.general.sharedLightMaps
					));
				}
				if (this.generalTechnical == false) {
					sink.accept(boolOption(
						"butter.option.low_latency",
						"butter.option.low_latency.tooltip",
						() -> draft.pacing.lowLatency,
						v -> draft.pacing.lowLatency = v,
						defaults.pacing.lowLatency
					));
				}
				if (this.generalTechnical == false) {
					sink.accept(boolOption(
						"butter.option.smooth_zoom_enabled",
						"butter.option.smooth_zoom_enabled.tooltip",
						() -> draft.quality.smoothZoomEnabled,
						v -> draft.quality.smoothZoomEnabled = v,
						defaults.quality.smoothZoomEnabled
					));
				}
				if (this.generalTechnical == false) {
					sink.accept(new FpsHudModeOptionRow());
				}
				if (this.generalTechnical == false) {
					sink.accept(new FpsHudPositionOptionRow());
				}
			}
			case VIDEO -> populateVanillaVideoTab(sink);
			case ADVANCED -> {
				sink.accept(new SectionHeaderRow(Component.translatable("butter.tab.advanced.general")));
				this.generalTechnical = true;
				try {
					populateTabRows(Tab.GENERAL, sink);
				} finally {
					this.generalTechnical = false;
				}
				for (Tab group : Tab.ADVANCED_GROUPS) {
					sink.accept(new SectionHeaderRow(Component.translatable(group.titleKey)));
					populateTabRows(group, sink);
				}
			}
			case VULKAN_CHUNKS -> {
				sink.accept(new VulkanStatusRow());
				sink.accept(new PipelineDiagnosticsRow());
				sink.accept(new SubsystemDiagnosticsRow());
				sink.accept(boolOption(
					"butter.option.vulkan_pipeline",
					"butter.option.vulkan_pipeline.tooltip",
					() -> draft.vulkanChunk.vulkanPipelineEnabled,
					v -> draft.vulkanChunk.vulkanPipelineEnabled = v,
					defaults.vulkanChunk.vulkanPipelineEnabled
				));
				sink.accept(boolOption(
					"butter.option.optimize_chunk_uploads",
					"butter.option.optimize_chunk_uploads.tooltip",
					() -> draft.vulkanChunk.optimizeChunkMeshUploads,
					v -> draft.vulkanChunk.optimizeChunkMeshUploads = v,
					defaults.vulkanChunk.optimizeChunkMeshUploads
				));
				sink.accept(boolOption(
					"butter.option.async_staging",
					"butter.option.async_staging.tooltip",
					() -> draft.vulkanChunk.vulkanAsyncStaging,
					v -> draft.vulkanChunk.vulkanAsyncStaging = v,
					defaults.vulkanChunk.vulkanAsyncStaging
				));
				sink.accept(boolOption(
					"butter.option.compact_vertex_layout",
					"butter.option.compact_vertex_layout.tooltip",
					() -> draft.vulkanChunk.compactVertexLayout,
					v -> draft.vulkanChunk.compactVertexLayout = v,
					defaults.vulkanChunk.compactVertexLayout
				));
				sink.accept(boolOption(
					"butter.option.compact_terrain_vertex",
					"butter.option.compact_terrain_vertex.tooltip",
					() -> draft.vulkanChunk.compactTerrainVertexFormat,
					v -> draft.vulkanChunk.compactTerrainVertexFormat = v,
					defaults.vulkanChunk.compactTerrainVertexFormat
				));
				sink.accept(boolOption(
					"butter.option.compact_terrain_mesher",
					"butter.option.compact_terrain_mesher.tooltip",
					() -> draft.vulkanChunk.compactTerrainMesher,
					v -> draft.vulkanChunk.compactTerrainMesher = v,
					defaults.vulkanChunk.compactTerrainMesher
				));
				sink.accept(boolOption(
					"butter.option.opaque_translucent_to_solid",
					"butter.option.opaque_translucent_to_solid.tooltip",
					() -> draft.vulkanChunk.opaqueTranslucentToSolid,
					v -> draft.vulkanChunk.opaqueTranslucentToSolid = v,
					defaults.vulkanChunk.opaqueTranslucentToSolid
				));
				sink.accept(boolOption(
					"butter.option.lean_mesh_culling",
					"butter.option.lean_mesh_culling.tooltip",
					() -> draft.vulkanChunk.leanMeshCulling,
					v -> draft.vulkanChunk.leanMeshCulling = v,
					defaults.vulkanChunk.leanMeshCulling
				));
				sink.accept(boolOption(
					"butter.option.omit_occluded_connected_faces",
					"butter.option.omit_occluded_connected_faces.tooltip",
					() -> draft.vulkanChunk.omitOccludedConnectedFaces,
					v -> draft.vulkanChunk.omitOccludedConnectedFaces = v,
					defaults.vulkanChunk.omitOccludedConnectedFaces
				));
				sink.accept(boolOption(
					"butter.option.region_multidraw_batching",
					"butter.option.region_multidraw_batching.tooltip",
					() -> draft.vulkanChunk.regionMultiDrawBatching,
					v -> draft.vulkanChunk.regionMultiDrawBatching = v,
					defaults.vulkanChunk.regionMultiDrawBatching
				));
				sink.accept(boolOption(
					"butter.option.distant_chunk_lod",
					"butter.option.distant_chunk_lod.tooltip",
					() -> draft.vulkanChunk.distantChunkLod,
					v -> draft.vulkanChunk.distantChunkLod = v,
					defaults.vulkanChunk.distantChunkLod
				));
				sink.accept(intOption(
					"butter.option.lod_start",
					"butter.option.lod_start.tooltip",
					6, 64, "butter.ui.unit.chunks",
					() -> draft.vulkanChunk.lodStartChunks,
					v -> draft.vulkanChunk.lodStartChunks = v,
					defaults.vulkanChunk.lodStartChunks
				));
				sink.accept(boolOption(
					"butter.option.reuse_block_copies",
					"butter.option.reuse_block_copies.tooltip",
					() -> draft.vulkanChunk.reuseBlockCopies,
					v -> draft.vulkanChunk.reuseBlockCopies = v,
					defaults.vulkanChunk.reuseBlockCopies
				));
				sink.accept(boolOption(
					"butter.option.mesh_cache",
					"butter.option.mesh_cache.tooltip",
					() -> draft.vulkanChunk.meshCache,
					v -> draft.vulkanChunk.meshCache = v,
					defaults.vulkanChunk.meshCache
				));
				sink.accept(boolOption(
					"butter.option.mesh_cache_disk",
					"butter.option.mesh_cache_disk.tooltip",
					() -> draft.vulkanChunk.meshCacheDisk,
					v -> draft.vulkanChunk.meshCacheDisk = v,
					defaults.vulkanChunk.meshCacheDisk
				));
				sink.accept(intOption(
					"butter.option.mesh_cache_disk_mb",
					"butter.option.mesh_cache_disk_mb.tooltip",
					64, 8192, "butter.ui.unit.mb",
					() -> draft.vulkanChunk.meshCacheDiskMb,
					v -> draft.vulkanChunk.meshCacheDiskMb = v,
					defaults.vulkanChunk.meshCacheDiskMb
				));
				sink.accept(intOption(
					"butter.option.max_builds",
					"butter.option.max_builds.tooltip",
					1, 16, "butter.ui.unit.builds",
					() -> draft.vulkanChunk.maxChunkBuildsPerFrame,
					v -> draft.vulkanChunk.maxChunkBuildsPerFrame = v,
					defaults.vulkanChunk.maxChunkBuildsPerFrame
				));
				sink.accept(intOption(
					"butter.option.max_uploads",
					"butter.option.max_uploads.tooltip",
					1, 16, "butter.ui.unit.uploads",
					() -> draft.vulkanChunk.maxChunkUploadsPerFrame,
					v -> draft.vulkanChunk.maxChunkUploadsPerFrame = v,
					defaults.vulkanChunk.maxChunkUploadsPerFrame
				));
				sink.accept(boolOption(
					"butter.option.prioritize_near",
					"butter.option.prioritize_near.tooltip",
					() -> draft.vulkanChunk.prioritizeNearChunks,
					v -> draft.vulkanChunk.prioritizeNearChunks = v,
					defaults.vulkanChunk.prioritizeNearChunks
				));
				sink.accept(boolOption(
					"butter.option.defer_distant",
					"butter.option.defer_distant.tooltip",
					() -> draft.vulkanChunk.deferDistantChunkMeshing,
					v -> draft.vulkanChunk.deferDistantChunkMeshing = v,
					defaults.vulkanChunk.deferDistantChunkMeshing
				));
				sink.accept(boolOption(
					"butter.option.fast_primitive_cube_mesher",
					"butter.option.fast_primitive_cube_mesher.tooltip",
					() -> draft.vulkanChunk.fastPrimitiveCubeMesher,
					v -> draft.vulkanChunk.fastPrimitiveCubeMesher = v,
					defaults.vulkanChunk.fastPrimitiveCubeMesher
				));
				sink.accept(boolOption(
					"butter.option.frapi_butter_lighting",
					"butter.option.frapi_butter_lighting.tooltip",
					() -> draft.vulkanChunk.frapiButterLighting,
					v -> draft.vulkanChunk.frapiButterLighting = v,
					defaults.vulkanChunk.frapiButterLighting
				));
				sink.accept(boolOption(
					"butter.option.async_translucency_sort",
					"butter.option.async_translucency_sort.tooltip",
					() -> draft.vulkanChunk.asyncTranslucencySort,
					v -> draft.vulkanChunk.asyncTranslucencySort = v,
					defaults.vulkanChunk.asyncTranslucencySort
				));
				sink.accept(boolOption(
					"butter.option.learned_region_sizes",
					"butter.option.learned_region_sizes.tooltip",
					() -> draft.vulkanChunk.learnedRegionSizes,
					v -> draft.vulkanChunk.learnedRegionSizes = v,
					defaults.vulkanChunk.learnedRegionSizes
				));
				sink.accept(boolOption(
					"butter.option.threaded_draw_list",
					"butter.option.threaded_draw_list.tooltip",
					() -> draft.vulkanChunk.threadedDrawList,
					v -> draft.vulkanChunk.threadedDrawList = v,
					defaults.vulkanChunk.threadedDrawList
				));
				sink.accept(boolOption(
					"butter.option.region_command_cache",
					"butter.option.region_command_cache.tooltip",
					() -> draft.vulkanChunk.regionCommandCache,
					v -> draft.vulkanChunk.regionCommandCache = v,
					defaults.vulkanChunk.regionCommandCache
				));
				sink.accept(doubleOption(
					"butter.option.translucency_sort_threshold",
					"butter.option.translucency_sort_threshold.tooltip",
					0.1, 4.0, 1, "butter.ui.unit.blocks",
					() -> draft.vulkanChunk.translucencySortThreshold,
					v -> draft.vulkanChunk.translucencySortThreshold = v,
					defaults.vulkanChunk.translucencySortThreshold
				));
			}
			case VISIBILITY -> {
				sink.accept(boolOption(
					"butter.option.view_driven_traversal",
					"butter.option.view_driven_traversal.tooltip",
					() -> draft.visibility.viewDrivenTraversal,
					v -> draft.visibility.viewDrivenTraversal = v,
					defaults.visibility.viewDrivenTraversal
				));
				sink.accept(boolOption(
					"butter.option.bitwise_visibility_graph",
					"butter.option.bitwise_visibility_graph.tooltip",
					() -> draft.visibility.bitwiseVisibilityGraph,
					v -> draft.visibility.bitwiseVisibilityGraph = v,
					defaults.visibility.bitwiseVisibilityGraph
				));
				sink.accept(intOption(
					"butter.option.below_camera_range",
					"butter.option.below_camera_range.tooltip",
					0, 128, "butter.ui.unit.blocks",
					() -> draft.visibility.belowCameraRangeBlocks,
					v -> draft.visibility.belowCameraRangeBlocks = v,
					defaults.visibility.belowCameraRangeBlocks
				));
				sink.accept(intOption(
					"butter.option.above_camera_range",
					"butter.option.above_camera_range.tooltip",
					0, 128, "butter.ui.unit.blocks",
					() -> draft.visibility.aboveCameraRangeBlocks,
					v -> draft.visibility.aboveCameraRangeBlocks = v,
					defaults.visibility.aboveCameraRangeBlocks
				));
				sink.accept(boolOption(
					"butter.option.below_feet_cut",
					"butter.option.below_feet_cut.tooltip",
					() -> draft.visibility.belowFeetMeshGenerationCut,
					v -> draft.visibility.belowFeetMeshGenerationCut = v,
					defaults.visibility.belowFeetMeshGenerationCut
				));
				sink.accept(intOption(
					"butter.option.below_feet_radius",
					"butter.option.below_feet_radius.tooltip",
					4, 32, "butter.ui.unit.blocks",
					() -> draft.visibility.belowFeetVisibilityRadius,
					v -> draft.visibility.belowFeetVisibilityRadius = v,
					defaults.visibility.belowFeetVisibilityRadius
				));
				sink.accept(boolOption(
					"butter.option.surface_cave_culling",
					"butter.option.surface_cave_culling.tooltip",
					() -> draft.visibility.surfaceCaveCulling,
					v -> draft.visibility.surfaceCaveCulling = v,
					defaults.visibility.surfaceCaveCulling
				));
				sink.accept(boolOption(
					"butter.option.prebuild_hidden_sections",
					"butter.option.prebuild_hidden_sections.tooltip",
					() -> draft.visibility.prebuildHiddenSections,
					v -> draft.visibility.prebuildHiddenSections = v,
					defaults.visibility.prebuildHiddenSections
				));
				sink.accept(intOption(
					"butter.option.cave_culling_margin",
					"butter.option.cave_culling_margin.tooltip",
					0, 32, "butter.ui.unit.blocks",
					() -> draft.visibility.caveCullingMargin,
					v -> draft.visibility.caveCullingMargin = v,
					defaults.visibility.caveCullingMargin
				));
				sink.accept(boolOption(
					"butter.option.directional_face_culling",
					"butter.option.directional_face_culling.tooltip",
					() -> draft.visibility.directionalFaceCulling,
					v -> draft.visibility.directionalFaceCulling = v,
					defaults.visibility.directionalFaceCulling
				));
				sink.accept(boolOption(
					"butter.option.hiz_occlusion_culling",
					"butter.option.hiz_occlusion_culling.tooltip",
					() -> draft.visibility.hiZOcclusionCulling,
					v -> draft.visibility.hiZOcclusionCulling = v,
					defaults.visibility.hiZOcclusionCulling
				));
				sink.accept(boolOption(
					"butter.option.gpu_occlusion_culling",
					"butter.option.gpu_occlusion_culling.tooltip",
					() -> draft.visibility.gpuOcclusionCulling,
					v -> draft.visibility.gpuOcclusionCulling = v,
					defaults.visibility.gpuOcclusionCulling
				));
				sink.accept(boolOption(
					"butter.option.hiz_only_when_gpu_limited",
					"butter.option.hiz_only_when_gpu_limited.tooltip",
					() -> draft.visibility.hiZOnlyWhenGpuLimited,
					v -> draft.visibility.hiZOnlyWhenGpuLimited = v,
					defaults.visibility.hiZOnlyWhenGpuLimited
				));
				sink.accept(boolOption(
					"butter.option.fog_section_culling",
					"butter.option.fog_section_culling.tooltip",
					() -> draft.visibility.fogSectionCulling,
					v -> draft.visibility.fogSectionCulling = v,
					defaults.visibility.fogSectionCulling
				));
				sink.accept(new IntChoiceOptionRow(
					"butter.option.leaf_culling_mode",
					"butter.option.leaf_culling_mode",
					3,
					() -> draft.visibility.leafCullingMode,
					v -> draft.visibility.leafCullingMode = v,
					defaults.visibility.leafCullingMode
				));
				sink.accept(boolOption(
					"butter.option.shadow_pass_face_culling",
					"butter.option.shadow_pass_face_culling.tooltip",
					() -> draft.visibility.shadowPassFaceCulling,
					v -> draft.visibility.shadowPassFaceCulling = v,
					defaults.visibility.shadowPassFaceCulling
				));
				sink.accept(boolOption(
					"butter.option.opening_portal_expansion",
					"butter.option.opening_portal_expansion.tooltip",
					() -> draft.visibility.openingPortalExpansion,
					v -> draft.visibility.openingPortalExpansion = v,
					defaults.visibility.openingPortalExpansion
				));
				sink.accept(boolOption(
					"butter.option.dynamic_frustum_hysteresis",
					"butter.option.dynamic_frustum_hysteresis.tooltip",
					() -> draft.visibility.dynamicFrustumHysteresis,
					v -> draft.visibility.dynamicFrustumHysteresis = v,
					defaults.visibility.dynamicFrustumHysteresis
				));
				sink.accept(boolOption(
					"butter.option.fast_frustum_box_test",
					"butter.option.fast_frustum_box_test.tooltip",
					() -> draft.visibility.fastFrustumBoxTest,
					v -> draft.visibility.fastFrustumBoxTest = v,
					defaults.visibility.fastFrustumBoxTest
				));
				sink.accept(doubleOption(
					"butter.option.hysteresis_sensitivity",
					"butter.option.hysteresis_sensitivity.tooltip",
					0.05, 1.00,
					() -> draft.visibility.hysteresisSensitivity,
					v -> draft.visibility.hysteresisSensitivity = v,
					defaults.visibility.hysteresisSensitivity
				));
			}
			case MODPACKS_ENTITIES -> {
				sink.accept(boolOption(
					"butter.option.modpack_auto_compat",
					"butter.option.modpack_auto_compat.tooltip",
					() -> draft.modpackEntities.modpackAutoCompat,
					v -> draft.modpackEntities.modpackAutoCompat = v,
					defaults.modpackEntities.modpackAutoCompat
				));
				sink.accept(boolOption(
					"butter.option.direct_vertex_writes",
					"butter.option.direct_vertex_writes.tooltip",
					() -> draft.modpackEntities.directVertexWrites,
					v -> draft.modpackEntities.directVertexWrites = v,
					defaults.modpackEntities.directVertexWrites
				));
				sink.accept(boolOption(
					"butter.option.merged_item_side_faces",
					"butter.option.merged_item_side_faces.tooltip",
					() -> draft.modpackEntities.mergedItemSideFaces,
					v -> draft.modpackEntities.mergedItemSideFaces = v,
					defaults.modpackEntities.mergedItemSideFaces
				));
				sink.accept(boolOption(
					"butter.option.optimized_entity_shadows",
					"butter.option.optimized_entity_shadows.tooltip",
					() -> draft.modpackEntities.optimizedEntityShadows,
					v -> draft.modpackEntities.optimizedEntityShadows = v,
					defaults.modpackEntities.optimizedEntityShadows
				));
				sink.accept(boolOption(
					"butter.option.throttle_failed_display_entities",
					"butter.option.throttle_failed_display_entities.tooltip",
					() -> draft.modpackEntities.throttleFailedDisplayEntities,
					v -> draft.modpackEntities.throttleFailedDisplayEntities = v,
					defaults.modpackEntities.throttleFailedDisplayEntities
				));
				sink.accept(boolOption(
					"butter.option.debounce_machine_rebuilds",
					"butter.option.debounce_machine_rebuilds.tooltip",
					() -> draft.modpackEntities.debounceMachineVisualRebuilds,
					v -> draft.modpackEntities.debounceMachineVisualRebuilds = v,
					defaults.modpackEntities.debounceMachineVisualRebuilds
				));
				sink.accept(intOption(
					"butter.option.visual_debounce_ticks",
					"butter.option.visual_debounce_ticks.tooltip",
					1, 10, "butter.ui.unit.ticks",
					() -> draft.modpackEntities.visualRebuildDebounceTicks,
					v -> draft.modpackEntities.visualRebuildDebounceTicks = v,
					defaults.modpackEntities.visualRebuildDebounceTicks
				));
				sink.accept(boolOption(
					"butter.option.intern_model_data",
					"butter.option.intern_model_data.tooltip",
					() -> draft.modpackEntities.internImmutableModelData,
					v -> draft.modpackEntities.internImmutableModelData = v,
					defaults.modpackEntities.internImmutableModelData
				));
				sink.accept(boolOption(
					"butter.option.cache_biome_light",
					"butter.option.cache_biome_light.tooltip",
					() -> draft.modpackEntities.cacheSectionBiomeLightBlend,
					v -> draft.modpackEntities.cacheSectionBiomeLightBlend = v,
					defaults.modpackEntities.cacheSectionBiomeLightBlend
				));
				sink.accept(boolOption(
					"butter.option.block_entity_culling",
					"butter.option.block_entity_culling.tooltip",
					() -> draft.modpackEntities.blockEntityDistanceCulling,
					v -> draft.modpackEntities.blockEntityDistanceCulling = v,
					defaults.modpackEntities.blockEntityDistanceCulling
				));
				sink.accept(intOption(
					"butter.option.block_entity_distance",
					"butter.option.block_entity_distance.tooltip",
					16, 256, "butter.ui.unit.blocks",
					() -> draft.modpackEntities.blockEntityRenderDistance,
					v -> draft.modpackEntities.blockEntityRenderDistance = v,
					defaults.modpackEntities.blockEntityRenderDistance
				));
				sink.accept(boolOption(
					"butter.option.entity_throttling",
					"butter.option.entity_throttling.tooltip",
					() -> draft.modpackEntities.entityTickThrottling,
					v -> draft.modpackEntities.entityTickThrottling = v,
					defaults.modpackEntities.entityTickThrottling
				));
				sink.accept(intOption(
					"butter.option.entity_throttle_distance",
					"butter.option.entity_throttle_distance.tooltip",
					12, 128, "butter.ui.unit.blocks",
					() -> draft.modpackEntities.entityThrottleDistance,
					v -> draft.modpackEntities.entityThrottleDistance = v,
					defaults.modpackEntities.entityThrottleDistance
				));
				sink.accept(intOption(
					"butter.option.entity_throttle_interval",
					"butter.option.entity_throttle_interval.tooltip",
					2, 8, "butter.ui.unit.frames",
					() -> draft.modpackEntities.entityThrottleInterval,
					v -> draft.modpackEntities.entityThrottleInterval = v,
					defaults.modpackEntities.entityThrottleInterval
				));
				sink.accept(boolOption(
					"butter.option.scale_entity_render_distance",
					"butter.option.scale_entity_render_distance.tooltip",
					() -> draft.modpackEntities.scaleEntityDistanceWithRenderDistance,
					v -> draft.modpackEntities.scaleEntityDistanceWithRenderDistance = v,
					defaults.modpackEntities.scaleEntityDistanceWithRenderDistance
				));
				sink.accept(intOption(
					"butter.option.entity_cull_distance",
					"butter.option.entity_cull_distance.tooltip",
					16, 256, "butter.ui.unit.blocks",
					() -> draft.modpackEntities.entityCullDistance,
					v -> draft.modpackEntities.entityCullDistance = v,
					defaults.modpackEntities.entityCullDistance
				));
				sink.accept(boolOption(
					"butter.option.skip_invisible_entities",
					"butter.option.skip_invisible_entities.tooltip",
					() -> draft.modpackEntities.skipInvisibleEntityUpdates,
					v -> draft.modpackEntities.skipInvisibleEntityUpdates = v,
					defaults.modpackEntities.skipInvisibleEntityUpdates
				));
				sink.accept(boolOption(
					"butter.option.occlusion_entity_culling",
					"butter.option.occlusion_entity_culling.tooltip",
					() -> draft.modpackEntities.occlusionEntityCulling,
					v -> draft.modpackEntities.occlusionEntityCulling = v,
					defaults.modpackEntities.occlusionEntityCulling
				));
				sink.accept(boolOption(
					"butter.option.fast_particles",
					"butter.option.fast_particles.tooltip",
					() -> draft.modpackEntities.fastParticles,
					v -> draft.modpackEntities.fastParticles = v,
					defaults.modpackEntities.fastParticles
				));
				sink.accept(boolOption(
					"butter.option.wall_culling",
					"butter.option.wall_culling.tooltip",
					() -> draft.modpackEntities.wallCulling,
					v -> draft.modpackEntities.wallCulling = v,
					defaults.modpackEntities.wallCulling
				));
				sink.accept(boolOption(
					"butter.option.offscreen_entity_tick_skip",
					"butter.option.offscreen_entity_tick_skip.tooltip",
					() -> draft.modpackEntities.offscreenEntityTickSkip,
					v -> draft.modpackEntities.offscreenEntityTickSkip = v,
					defaults.modpackEntities.offscreenEntityTickSkip
				));
				sink.accept(boolOption(
					"butter.option.offscreen_block_entity_tick_skip",
					"butter.option.offscreen_block_entity_tick_skip.tooltip",
					() -> draft.modpackEntities.offscreenBlockEntityTickSkip,
					v -> draft.modpackEntities.offscreenBlockEntityTickSkip = v,
					defaults.modpackEntities.offscreenBlockEntityTickSkip
				));
				sink.accept(intOption(
					"butter.option.occlusion_culling_min_distance",
					"butter.option.occlusion_culling_min_distance.tooltip",
					8, 128, "butter.ui.unit.blocks",
					() -> draft.modpackEntities.occlusionCullingMinDistance,
					v -> draft.modpackEntities.occlusionCullingMinDistance = v,
					defaults.modpackEntities.occlusionCullingMinDistance
				));
			}
			case FRAME_PACING -> {
				sink.accept(boolOption(
					"butter.option.adaptive_frame_pacing",
					"butter.option.adaptive_frame_pacing.tooltip",
					() -> draft.pacing.adaptiveFramePacing,
					v -> draft.pacing.adaptiveFramePacing = v,
					defaults.pacing.adaptiveFramePacing
				));
				sink.accept(doubleOption(
					"butter.option.target_frametime",
					"butter.option.target_frametime.tooltip",
					4.0, 33.3, 1, "butter.ui.unit.ms",
					() -> draft.pacing.targetFrameTimeMs,
					v -> draft.pacing.targetFrameTimeMs = v,
					defaults.pacing.targetFrameTimeMs
				));
				sink.accept(boolOption(
					"butter.option.smooth_spikes",
					"butter.option.smooth_spikes.tooltip",
					() -> draft.pacing.smoothFrametimeSpikes,
					v -> draft.pacing.smoothFrametimeSpikes = v,
					defaults.pacing.smoothFrametimeSpikes
				));
				sink.accept(boolOption(
					"butter.option.defer_particles",
					"butter.option.defer_particles.tooltip",
					() -> draft.pacing.deferCosmeticParticlesOverBudget,
					v -> draft.pacing.deferCosmeticParticlesOverBudget = v,
					defaults.pacing.deferCosmeticParticlesOverBudget
				));
				sink.accept(boolOption(
					"butter.option.spread_network_packets",
					"butter.option.spread_network_packets.tooltip",
					() -> draft.pacing.spreadNetworkPackets,
					v -> draft.pacing.spreadNetworkPackets = v,
					defaults.pacing.spreadNetworkPackets
				));
				sink.accept(boolOption(
					"butter.option.pipeline_warmup",
					"butter.option.pipeline_warmup.tooltip",
					() -> draft.pacing.pipelineWarmup,
					v -> draft.pacing.pipelineWarmup = v,
					defaults.pacing.pipelineWarmup
				));				sink.accept(boolOption(
					"butter.option.vulkan_pipeline_disk_cache",
					"butter.option.vulkan_pipeline_disk_cache.tooltip",
					() -> draft.pacing.vulkanPipelineDiskCache,
					v -> draft.pacing.vulkanPipelineDiskCache = v,
					defaults.pacing.vulkanPipelineDiskCache
				));				sink.accept(boolOption(
					"butter.option.adaptive_vsync",
					"butter.option.adaptive_vsync.tooltip",
					() -> draft.pacing.adaptiveVsync,
					v -> draft.pacing.adaptiveVsync = v,
					defaults.pacing.adaptiveVsync
				));
				sink.accept(boolOption(
					"butter.option.sound_channel_guard",
					"butter.option.sound_channel_guard.tooltip",
					() -> draft.pacing.soundChannelGuard,
					v -> draft.pacing.soundChannelGuard = v,
					defaults.pacing.soundChannelGuard
				));
				sink.accept(boolOption(
					"butter.option.client_light_copy_throttle",
					"butter.option.client_light_copy_throttle.tooltip",
					() -> draft.pacing.clientLightCopyThrottle,
					v -> draft.pacing.clientLightCopyThrottle = v,
					defaults.pacing.clientLightCopyThrottle
				));
				sink.accept(boolOption(
					"butter.option.client_light_update_budget",
					"butter.option.client_light_update_budget.tooltip",
					() -> draft.pacing.clientLightUpdateBudget,
					v -> draft.pacing.clientLightUpdateBudget = v,
					defaults.pacing.clientLightUpdateBudget
				));
				sink.accept(boolOption(
					"butter.option.direct_atlas_upload",
					"butter.option.direct_atlas_upload.tooltip",
					() -> draft.pacing.directAtlasUpload,
					v -> draft.pacing.directAtlasUpload = v,
					defaults.pacing.directAtlasUpload
				));
				sink.accept(boolOption(
					"butter.option.skip_redundant_vulkan_state",
					"butter.option.skip_redundant_vulkan_state.tooltip",
					() -> draft.pacing.skipRedundantVulkanState,
					v -> draft.pacing.skipRedundantVulkanState = v,
					defaults.pacing.skipRedundantVulkanState
				));
				sink.accept(boolOption(
					"butter.option.disable_gpu_crash_markers",
					"butter.option.disable_gpu_crash_markers.tooltip",
					() -> draft.pacing.disableGpuCrashMarkers,
					v -> draft.pacing.disableGpuCrashMarkers = v,
					defaults.pacing.disableGpuCrashMarkers
				));
				sink.accept(intOption(
					"butter.option.chunk_budget_percent",
					"butter.option.chunk_budget_percent.tooltip",
					10, 70, "butter.ui.unit.percent",
					() -> draft.pacing.chunkBudgetPercent,
					v -> draft.pacing.chunkBudgetPercent = v,
					defaults.pacing.chunkBudgetPercent
				));
				sink.accept(doubleOption(
					"butter.option.max_mesh_upload_ms",
					"butter.option.max_mesh_upload_ms.tooltip",
					2.0, 16.0, 1, "butter.ui.unit.ms",
					() -> draft.pacing.maxMeshUploadMsPerFrame,
					v -> draft.pacing.maxMeshUploadMsPerFrame = v,
					defaults.pacing.maxMeshUploadMsPerFrame
				));
			}
			case SERVER -> {
				sink.accept(boolOption(
					"butter.option.skip_chunk_section_locks",
					"butter.option.skip_chunk_section_locks.tooltip",
					() -> draft.server.skipChunkSectionLocks,
					v -> draft.server.skipChunkSectionLocks = v,
					defaults.server.skipChunkSectionLocks
				));
				sink.accept(boolOption(
					"butter.option.skip_idle_navigation_checks",
					"butter.option.skip_idle_navigation_checks.tooltip",
					() -> draft.server.skipIdleNavigationChecks,
					v -> draft.server.skipIdleNavigationChecks = v,
					defaults.server.skipIdleNavigationChecks
				));
				sink.accept(boolOption(
					"butter.option.skip_useless_villager_poi_scans",
					"butter.option.skip_useless_villager_poi_scans.tooltip",
					() -> draft.server.skipUselessVillagerPoiScans,
					v -> draft.server.skipUselessVillagerPoiScans = v,
					defaults.server.skipUselessVillagerPoiScans
				));
				sink.accept(boolOption(
					"butter.option.fast_entity_tick_list",
					"butter.option.fast_entity_tick_list.tooltip",
					() -> draft.server.fastEntityTickList,
					v -> draft.server.fastEntityTickList = v,
					defaults.server.fastEntityTickList
				));
				sink.accept(boolOption(
					"butter.option.sleep_idle_block_entities",
					"butter.option.sleep_idle_block_entities.tooltip",
					() -> draft.server.sleepIdleBlockEntities,
					v -> draft.server.sleepIdleBlockEntities = v,
					defaults.server.sleepIdleBlockEntities
				));
				sink.accept(boolOption(
					"butter.option.index_solid_entities",
					"butter.option.index_solid_entities.tooltip",
					() -> draft.server.indexSolidEntities,
					v -> draft.server.indexSolidEntities = v,
					defaults.server.indexSolidEntities
				));
				sink.accept(boolOption(
					"butter.option.fast_block_collisions",
					"butter.option.fast_block_collisions.tooltip",
					() -> draft.server.fastBlockCollisions,
					v -> draft.server.fastBlockCollisions = v,
					defaults.server.fastBlockCollisions
				));
				sink.accept(boolOption(
					"butter.option.fast_hopper_entity_lookup",
					"butter.option.fast_hopper_entity_lookup.tooltip",
					() -> draft.server.fastHopperEntityLookup,
					v -> draft.server.fastHopperEntityLookup = v,
					defaults.server.fastHopperEntityLookup
				));
				sink.accept(boolOption(
					"butter.option.sleep_idle_hoppers",
					"butter.option.sleep_idle_hoppers.tooltip",
					() -> draft.server.sleepIdleHoppers,
					v -> draft.server.sleepIdleHoppers = v,
					defaults.server.sleepIdleHoppers
				));
				sink.accept(boolOption(
					"butter.option.fast_mob_brains",
					"butter.option.fast_mob_brains.tooltip",
					() -> draft.server.fastMobBrains,
					v -> draft.server.fastMobBrains = v,
					defaults.server.fastMobBrains
				));
				sink.accept(boolOption(
					"butter.option.fast_pathfinding",
					"butter.option.fast_pathfinding.tooltip",
					() -> draft.server.fastPathfinding,
					v -> draft.server.fastPathfinding = v,
					defaults.server.fastPathfinding
				));
				sink.accept(boolOption(
					"butter.option.fast_poi_search",
					"butter.option.fast_poi_search.tooltip",
					() -> draft.server.fastPoiSearch,
					v -> draft.server.fastPoiSearch = v,
					defaults.server.fastPoiSearch
				));
				sink.accept(boolOption(
					"butter.option.fast_sensors",
					"butter.option.fast_sensors.tooltip",
					() -> draft.server.fastSensors,
					v -> draft.server.fastSensors = v,
					defaults.server.fastSensors
				));
				sink.accept(boolOption(
					"butter.option.fast_mob_goals",
					"butter.option.fast_mob_goals.tooltip",
					() -> draft.server.fastMobGoals,
					v -> draft.server.fastMobGoals = v,
					defaults.server.fastMobGoals
				));
				sink.accept(boolOption(
					"butter.option.fast_random_ticks",
					"butter.option.fast_random_ticks.tooltip",
					() -> draft.server.fastRandomTicks,
					v -> draft.server.fastRandomTicks = v,
					defaults.server.fastRandomTicks
				));
				sink.accept(boolOption(
					"butter.option.fast_item_merging",
					"butter.option.fast_item_merging.tooltip",
					() -> draft.server.fastItemMerging,
					v -> draft.server.fastItemMerging = v,
					defaults.server.fastItemMerging
				));
				sink.accept(boolOption(
					"butter.option.fast_explosions",
					"butter.option.fast_explosions.tooltip",
					() -> draft.server.fastExplosions,
					v -> draft.server.fastExplosions = v,
					defaults.server.fastExplosions
				));
				sink.accept(boolOption(
					"butter.option.fast_fluids",
					"butter.option.fast_fluids.tooltip",
					() -> draft.server.fastFluids,
					v -> draft.server.fastFluids = v,
					defaults.server.fastFluids
				));
				sink.accept(boolOption(
					"butter.option.tag_selector_index",
					"butter.option.tag_selector_index.tooltip",
					() -> draft.server.tagSelectorIndex,
					v -> draft.server.tagSelectorIndex = v,
					defaults.server.tagSelectorIndex
				));
				sink.accept(boolOption(
					"butter.option.reuse_palette_buffers",
					"butter.option.reuse_palette_buffers.tooltip",
					() -> draft.server.reusePaletteBuffers,
					v -> draft.server.reusePaletteBuffers = v,
					defaults.server.reusePaletteBuffers
				));
				sink.accept(boolOption(
					"butter.option.fast_mob_spawning",
					"butter.option.fast_mob_spawning.tooltip",
					() -> draft.server.fastMobSpawning,
					v -> draft.server.fastMobSpawning = v,
					defaults.server.fastMobSpawning
				));
			}
			case QUALITY -> {
				sink.accept(boolOption(
					"butter.option.smart_texture_animation_culling",
					"butter.option.smart_texture_animation_culling.tooltip",
					() -> draft.quality.smartTextureAnimationCulling,
					v -> draft.quality.smartTextureAnimationCulling = v,
					defaults.quality.smartTextureAnimationCulling
				));
				sink.accept(intOption(
					"butter.option.animated_texture_distance",
					"butter.option.animated_texture_distance.tooltip",
					8, 128, "butter.ui.unit.blocks",
					() -> draft.quality.animatedTextureDistance,
					v -> draft.quality.animatedTextureDistance = v,
					defaults.quality.animatedTextureDistance
				));
				sink.accept(intOption(
					"butter.option.offscreen_animation_divisor",
					"butter.option.offscreen_animation_divisor.tooltip",
					0, 16, "butter.ui.unit.ticks",
					() -> draft.quality.offscreenAnimationDivisor,
					v -> draft.quality.offscreenAnimationDivisor = v,
					defaults.quality.offscreenAnimationDivisor
				));
				sink.accept(doubleOption(
					"butter.option.terrain_fog_multiplier",
					"butter.option.terrain_fog_multiplier.tooltip",
					0.25, 3.0, 2, "butter.ui.unit.multiplier",
					() -> draft.quality.terrainFogMultiplier,
					v -> draft.quality.terrainFogMultiplier = v,
					defaults.quality.terrainFogMultiplier
				));
				sink.accept(doubleOption(
					"butter.option.underwater_fog_multiplier",
					"butter.option.underwater_fog_multiplier.tooltip",
					0.25, 3.0, 2, "butter.ui.unit.multiplier",
					() -> draft.quality.underwaterFogMultiplier,
					v -> draft.quality.underwaterFogMultiplier = v,
					defaults.quality.underwaterFogMultiplier
				));
				sink.accept(doubleOption(
					"butter.option.weather_particle_density",
					"butter.option.weather_particle_density.tooltip",
					0.0, 1.0, 2, "butter.ui.unit.multiplier",
					() -> draft.quality.weatherParticleDensity,
					v -> draft.quality.weatherParticleDensity = v,
					defaults.quality.weatherParticleDensity
				));
				sink.accept(boolOption(
					"butter.option.render_clouds",
					"butter.option.render_clouds.tooltip",
					() -> draft.quality.renderClouds,
					v -> draft.quality.renderClouds = v,
					defaults.quality.renderClouds
				));
				sink.accept(boolOption(
					"butter.option.render_vignette",
					"butter.option.render_vignette.tooltip",
					() -> draft.quality.renderVignette,
					v -> draft.quality.renderVignette = v,
					defaults.quality.renderVignette
				));
				sink.accept(boolOption(
					"butter.option.text_split_cache",
					"butter.option.text_split_cache.tooltip",
					() -> draft.quality.textSplitCache,
					v -> draft.quality.textSplitCache = v,
					defaults.quality.textSplitCache
				));
				sink.accept(boolOption(
					"butter.option.tooltip_cache",
					"butter.option.tooltip_cache.tooltip",
					() -> draft.quality.tooltipCache,
					v -> draft.quality.tooltipCache = v,
					defaults.quality.tooltipCache
				));
				sink.accept(boolOption(
					"butter.option.hud_throttle",
					"butter.option.hud_throttle.tooltip",
					() -> draft.quality.hudThrottleHeavyElements,
					v -> draft.quality.hudThrottleHeavyElements = v,
					defaults.quality.hudThrottleHeavyElements
				));
				sink.accept(intOption(
					"butter.option.hud_refresh_hz",
					"butter.option.hud_refresh_hz.tooltip",
					10, 120, "butter.ui.unit.hz",
					() -> draft.quality.hudHeavyElementRefreshHz,
					v -> draft.quality.hudHeavyElementRefreshHz = v,
					defaults.quality.hudHeavyElementRefreshHz
				));
				sink.accept(intOption(
					"butter.option.hud_threshold",
					"butter.option.hud_threshold.tooltip",
					20, 2000, "butter.ui.unit.micros",
					() -> draft.quality.hudHeavyElementThresholdMicros,
					v -> draft.quality.hudHeavyElementThresholdMicros = v,
					defaults.quality.hudHeavyElementThresholdMicros
				));
				sink.accept(boolOption(
					"butter.option.prewarm_entity_models",
					"butter.option.prewarm_entity_models.tooltip",
					() -> draft.quality.prewarmEntityModels,
					v -> draft.quality.prewarmEntityModels = v,
					defaults.quality.prewarmEntityModels
				));
				sink.accept(boolOption(
					"butter.option.smooth_zoom_enabled",
					"butter.option.smooth_zoom_enabled.tooltip",
					() -> draft.quality.smoothZoomEnabled,
					v -> draft.quality.smoothZoomEnabled = v,
					defaults.quality.smoothZoomEnabled
				));
				sink.accept(doubleOption(
					"butter.option.zoom_fov_multiplier",
					"butter.option.zoom_fov_multiplier.tooltip",
					0.10, 0.60, 2, "butter.ui.unit.multiplier",
					() -> draft.quality.zoomFovMultiplier,
					v -> draft.quality.zoomFovMultiplier = v,
					defaults.quality.zoomFovMultiplier
				));
				sink.accept(doubleOption(
					"butter.option.zoom_smoothness",
					"butter.option.zoom_smoothness.tooltip",
					0.05, 1.00, 2, "butter.ui.unit.multiplier",
					() -> draft.quality.zoomSmoothness,
					v -> draft.quality.zoomSmoothness = v,
					defaults.quality.zoomSmoothness
				));
				sink.accept(boolOption(
					"butter.option.zoom_reduce_mouse_sensitivity",
					"butter.option.zoom_reduce_mouse_sensitivity.tooltip",
					() -> draft.quality.zoomReduceMouseSensitivity,
					v -> draft.quality.zoomReduceMouseSensitivity = v,
					defaults.quality.zoomReduceMouseSensitivity
				));
			}
			case LEARNING -> {
				sink.accept(boolOption(
					"butter.option.adaptive_learning",
					"butter.option.adaptive_learning.tooltip",
					() -> draft.learning.adaptiveLearningEnabled,
					v -> draft.learning.adaptiveLearningEnabled = v,
					defaults.learning.adaptiveLearningEnabled
				));
				sink.accept(new AggressivenessOptionRow());
				sink.accept(doubleOption(
					"butter.option.learning_rate",
					"butter.option.learning_rate.tooltip",
					0.01, 0.50,
					() -> draft.learning.learningRate,
					v -> draft.learning.learningRate = v,
					defaults.learning.learningRate
				));
				sink.accept(intOption(
					"butter.option.adaptation_window",
					"butter.option.adaptation_window.tooltip",
					3, 60, "butter.ui.unit.seconds",
					() -> draft.learning.adaptationWindowSeconds,
					v -> draft.learning.adaptationWindowSeconds = v,
					defaults.learning.adaptationWindowSeconds
				));
				sink.accept(boolOption(
					"butter.option.persist_weights",
					"butter.option.persist_weights.tooltip",
					() -> draft.learning.persistLearnedWeights,
					v -> draft.learning.persistLearnedWeights = v,
					defaults.learning.persistLearnedWeights
				));
				sink.accept(new ActionOptionRow(
					"butter.option.reset_world_memory",
					"butter.option.reset_world_memory.btn",
					"butter.option.reset_world_memory.tooltip",
					() -> {
						WorldPatternLearner.getInstance().resetCurrentWorldMemory();
						setStatus(Component.translatable("butter.ui.status.memory_reset")
							.withStyle(ChatFormatting.YELLOW));
					}
				));
			}
		}
	}

	private void populateVanillaVideoTab(Consumer<OptionRow> sink) {
		if (this.minecraft == null) {
			return;
		}
		Options options = this.minecraft.options;
		Window window = this.minecraft.getWindow();

		if (options.isRestartRequiredToApplyVideoSettings()) {
			sink.accept(new SectionHeaderRow(
				Component.translatable("options.restartRequired").withStyle(ChatFormatting.YELLOW, ChatFormatting.BOLD)
			));
		}

		sink.accept(new ActionOptionRow(
			"butter.option.open_vanilla_video",
			"butter.option.open_vanilla_video.btn",
			"butter.option.open_vanilla_video.tooltip",
			this::openVanillaVideoSettings
		));

		// Display header + options
		sink.accept(new SectionHeaderRow(
			Component.translatable("options.video.display.header").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)
		));

		OptionInstance<Integer> fullscreenOption = buildFullscreenResolutionOption(window);
		sink.accept(new VanillaSingleOptionRow(fullscreenOption.createButton(options, 0, 0, 310)));

		List<OptionInstance<?>> displayOpts = new ArrayList<>();
		displayOpts.add(options.framerateLimit());
		displayOpts.add(options.enableVsync());
		displayOpts.add(options.inactivityFpsLimit());
		displayOpts.add(options.guiScale());
		displayOpts.add(options.fullscreen());
		displayOpts.add(options.exclusiveFullscreen());
		displayOpts.add(options.gamma());
		displayOpts.add(options.preferredGraphicsBackend());
		if (MacosUtil.IS_MACOS) {
			displayOpts.add(options.macFullscreenMenuVisibility());
		}
		addVanillaOptionPairs(options, displayOpts, sink);

		// Quality header + preset + options
		sink.accept(new SectionHeaderRow(
			Component.translatable("options.video.quality.header").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)
		));
		sink.accept(new VanillaSingleOptionRow(options.graphicsPreset().createButton(options, 0, 0, 310)));

		List<OptionInstance<?>> qualityOpts = List.of(
			options.biomeBlendRadius(),
			options.renderDistance(),
			options.prioritizeChunkUpdates(),
			options.simulationDistance(),
			options.ambientOcclusion(),
			options.cloudStatus(),
			options.particles(),
			options.mipmapLevels(),
			options.entityShadows(),
			options.entityDistanceScaling(),
			options.menuBackgroundBlurriness(),
			options.cloudRange(),
			options.cutoutLeaves(),
			options.improvedTransparency(),
			options.textureFiltering(),
			options.maxAnisotropyBit(),
			options.weatherRadius()
		);
		addVanillaOptionPairs(options, qualityOpts, sink);

		// Preferences header + options
		sink.accept(new SectionHeaderRow(
			Component.translatable("options.video.preferences.header").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)
		));
		List<OptionInstance<?>> prefOpts = List.of(
			options.showAutosaveIndicator(),
			options.vignette(),
			options.attackIndicator(),
			options.chunkSectionFadeInTime()
		);
		addVanillaOptionPairs(options, prefOpts, sink);
	}

	private void addVanillaOptionPairs(Options options, List<OptionInstance<?>> list, Consumer<OptionRow> sink) {
		for (int i = 0; i < list.size(); i += 2) {
			OptionInstance<?> leftOpt = list.get(i);
			AbstractWidget leftWidget = leftOpt.createButton(options, 0, 0, 220);
			if (leftOpt == options.maxAnisotropyBit()) {
				this.maxAnisotropyWidget = leftWidget;
			}

			AbstractWidget rightWidget = null;
			if (i + 1 < list.size()) {
				OptionInstance<?> rightOpt = list.get(i + 1);
				rightWidget = rightOpt.createButton(options, 0, 0, 220);
				if (rightOpt == options.maxAnisotropyBit()) {
					this.maxAnisotropyWidget = rightWidget;
				}
			}

			sink.accept(new VanillaPairOptionRow(leftWidget, rightWidget));
		}
	}

	private OptionInstance<Integer> buildFullscreenResolutionOption(Window window) {
		this.fullscreenModeMonitor = window.findBestMonitor();
		int currentModeIndex = this.fullscreenModeMonitor != null
			? window.getPreferredFullscreenVideoMode().map(this.fullscreenModeMonitor::indexOfMode).orElse(-1)
			: -1;
		int maxIndex = this.fullscreenModeMonitor != null ? this.fullscreenModeMonitor.modeCount() - 1 : -1;

		return new OptionInstance<>(
			"options.fullscreen.exclusive.mode",
			OptionInstance.cachedConstantTooltip(Component.translatable("options.fullscreen.exclusive.mode.tooltip")),
			(caption, value) -> {
				if (this.fullscreenModeMonitor == null) {
					return Component.translatable("options.fullscreen.unavailable");
				}
				if (value == -1) {
					return Options.genericValueLabel(caption, Component.translatable("options.fullscreen.current"));
				}
				VideoMode mode = this.fullscreenModeMonitor.mode(value);
				return Options.genericValueLabel(
					caption,
					Component.translatable(
						"options.fullscreen.entry",
						mode.getWidth(),
						mode.getHeight(),
						mode.refreshRateLabel(),
						mode.getRedBits() + mode.getGreenBits() + mode.getBlueBits()
					)
				);
			},
			new OptionInstance.IntRange(-1, maxIndex),
			currentModeIndex,
			value -> {
				if (this.fullscreenModeMonitor != null) {
					window.setPreferredFullscreenVideoMode(
						value == -1 ? Optional.empty() : Optional.of(this.fullscreenModeMonitor.mode(value))
					);
				}
			}
		);
	}

	private void commitVanillaVideoChanges() {
		if (this.minecraft == null) {
			return;
		}
		this.minecraft.getWindow().changeFullscreenVideoMode();
		Options options = this.minecraft.options;
		options.save();

		if (capturedInitialVideoState) {
			int currentMipmap = options.mipmapLevels().get();
			int currentAniso = options.maxAnisotropyBit().get();
			TextureFilteringMethod currentFiltering = options.textureFiltering().get();
			if (currentMipmap != oldMipmapLevels
				|| currentAniso != oldMaxAnisotropyBit
				|| currentFiltering != oldTextureFiltering) {
				this.oldMipmapLevels = currentMipmap;
				this.oldMaxAnisotropyBit = currentAniso;
				this.oldTextureFiltering = currentFiltering;
				this.minecraft.updateMaxMipLevel(currentMipmap);
				this.minecraft.delayTextureReload();
			}
		}
	}

	private void applyChanges() {
		ButterConfigManager.applyAndSave(draft);
		draft = ButterConfigManager.get().copy();
		commitVanillaVideoChanges();
		setStatus(Component.translatable("butter.ui.status.applied").withStyle(ChatFormatting.GREEN));
	}

	private void restoreAllDefaults() {
		draft = ButterConfig.createDefault();
		init();
		setStatus(Component.translatable("butter.ui.status.restored").withStyle(ChatFormatting.YELLOW));
	}

	private void selectProfile(ButterProfile profile) {
		draft.applyProfile(profile);
		init();
		setStatus(Component.translatable("butter.ui.status.profile_selected", profile.getDisplayNameComponent())
			.withStyle(ChatFormatting.AQUA));
	}

	private void markCustomProfile() {
		if (draft.general.profile != ButterProfile.CUSTOM) {
			draft.general.profile = ButterProfile.CUSTOM;
		}
	}

	private void setStatus(Component message) {
		this.statusMessage = message;
		this.statusExpiresAtMs = System.currentTimeMillis() + 5000L;
	}

	private boolean isDarkTheme() {
		return draft.general.uiDarkMode;
	}

	private void toggleThemeMode() {
		draft.general.uiDarkMode = !draft.general.uiDarkMode;
		ButterConfigManager.get().general.uiDarkMode = draft.general.uiDarkMode;
		ButterConfigManager.save();
		init();
	}

	private int bgTop() {
		return isDarkTheme() ? DARK_BG_TOP : LIGHT_BG_TOP;
	}

	private int bgBottom() {
		return isDarkTheme() ? DARK_BG_BOTTOM : LIGHT_BG_BOTTOM;
	}

	private int headerBg() {
		return isDarkTheme() ? DARK_HEADER_BG : LIGHT_HEADER_BG;
	}

	private int sidebarBg() {
		return isDarkTheme() ? DARK_SIDEBAR_BG : LIGHT_SIDEBAR_BG;
	}

	private int listBg() {
		return isDarkTheme() ? DARK_LIST_BG : LIGHT_LIST_BG;
	}

	private int footerBg() {
		return isDarkTheme() ? DARK_FOOTER_BG : LIGHT_FOOTER_BG;
	}

	private int cardBg(boolean hovered) {
		if (isDarkTheme()) {
			return hovered ? DARK_CARD_HOVER : DARK_CARD_BG;
		}
		return hovered ? LIGHT_CARD_HOVER : LIGHT_CARD_BG;
	}

	private int cardBorder(boolean hovered) {
		if (isDarkTheme()) {
			return hovered ? DARK_CARD_BORDER_HOVER : DARK_CARD_BORDER;
		}
		return hovered ? LIGHT_CARD_BORDER_HOVER : LIGHT_CARD_BORDER;
	}

	private int textPrimary() {
		return isDarkTheme() ? DARK_TEXT_PRIMARY : LIGHT_TEXT_PRIMARY;
	}

	private int textMuted() {
		return isDarkTheme() ? DARK_TEXT_MUTED : LIGHT_TEXT_MUTED;
	}

	private boolean textShadow() {
		return isDarkTheme();
	}

	private int accentGold() {
		return isDarkTheme() ? COLOR_BUTTER_GOLD : 0xFFD49514;
	}

	private int accentGoldBright() {
		return isDarkTheme() ? COLOR_BUTTER_GOLD_BRIGHT : 0xFF9E6B06;
	}

	private int accentGoldDim() {
		return isDarkTheme() ? COLOR_BUTTER_GOLD_DIM : 0x88C98F14;
	}

	private int accentGoldTint() {
		return isDarkTheme() ? COLOR_BUTTER_GOLD_TINT : 0x3DF5C542;
	}

	private int dividerColor() {
		return isDarkTheme() ? DARK_DIVIDER : LIGHT_DIVIDER;
	}

	private void drawCentered(GuiGraphicsExtractor graphics, Component text, int cx, int y, int color, boolean shadow) {
		graphics.text(this.font, text, cx - this.font.width(text) / 2, y, color, shadow);
	}

	private void drawCentered(GuiGraphicsExtractor graphics, String text, int cx, int y, int color, boolean shadow) {
		graphics.text(this.font, text, cx - this.font.width(text) / 2, y, color, shadow);
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		if (this.minecraft != null && this.minecraft.level == null) {
			this.extractPanorama(graphics, delta);
		}
		this.extractBlurredBackground(graphics);

		// Dual-theme backdrop (Dark: Warm Obsidian & Gold | Light: Butter Cream & Honey Gold)
		graphics.fillGradient(0, 0, this.width, this.height, bgTop(), bgBottom());

		// Header chrome
		graphics.fill(0, 0, this.width, HEADER_HEIGHT, headerBg());
		graphics.fill(0, HEADER_HEIGHT - 1, this.width, HEADER_HEIGHT, accentGoldDim());

		// Sidebar chrome (wide mode)
		if (this.usingSidebar && this.sidebarWidth > 0) {
			graphics.fill(0, HEADER_HEIGHT, this.sidebarWidth, this.height - FOOTER_HEIGHT, sidebarBg());
			graphics.fill(this.sidebarWidth - 1, HEADER_HEIGHT, this.sidebarWidth, this.height - FOOTER_HEIGHT, dividerColor());
		}

		// Footer chrome
		int footerTop = this.height - FOOTER_HEIGHT;
		graphics.fill(0, footerTop, this.width, this.height, footerBg());
		graphics.fill(0, footerTop, this.width, footerTop + 1, accentGoldDim());
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
		if (this.maxAnisotropyWidget != null && this.minecraft != null) {
			this.maxAnisotropyWidget.active =
				this.minecraft.options.textureFiltering().get() == TextureFilteringMethod.ANISOTROPIC;
		}

		// Draw search box background/border/icon behind EditBox and ClearButton so white text stays crisp
		drawSearchBoxChrome(graphics);

		super.extractRenderState(graphics, mouseX, mouseY, delta);

		// Stylized Butter Block Emblem
		drawButterEmblem(graphics, 12, 12);

		// Title & active profile subtitle + version
		graphics.text(this.font, this.title, 36, 9, accentGoldBright(), textShadow());
		Component profileSubtitle = Component.translatable(
			"butter.ui.subtitle.profile",
			draft.general.profile.getDisplayNameComponent()
		);
		graphics.text(this.font, profileSubtitle, 36, 22, textMuted(), textShadow());
		if (!this.modVersionLabel.isEmpty()) {
			int vx = 36 + this.font.width(profileSubtitle) + 6;
			if (vx + this.font.width(this.modVersionLabel) + 6 < this.searchFrameX) {
				graphics.text(this.font, this.modVersionLabel, vx, 22, accentGold(), textShadow());
			}
		}

		// Live match count pill on right side of search box when unfocused
		drawSearchMatchCount(graphics);

		// Live mini-monitor in top-right corner
		renderMiniMonitor(graphics);

		// Floating status toast above footer
		if (!statusMessage.getString().isEmpty() && System.currentTimeMillis() < statusExpiresAtMs) {
			int msgW = this.font.width(statusMessage) + 18;
			int toastX = this.sidebarWidth + (this.width - this.sidebarWidth - msgW) / 2;
			int toastY = this.height - FOOTER_HEIGHT - 22;
			graphics.fill(toastX, toastY, toastX + msgW, toastY + 17, isDarkTheme() ? 0xE614161E : 0xF5FFF9EB);
			graphics.outline(toastX, toastY, msgW, 17, accentGoldDim());
			drawCentered(graphics, statusMessage, toastX + msgW / 2, toastY + 4, textPrimary(), textShadow());
		}
	}

	private void drawButterEmblem(GuiGraphicsExtractor graphics, int x, int y) {
		// Stylized golden butter ingot/block icon
		graphics.fill(x + 1, y + 3, x + 19, y + 18, 0x44000000);
		graphics.fillGradient(x, y + 2, x + 18, y + 17, 0xFFFFEA8A, 0xFFE6A71E);
		graphics.fill(x + 1, y + 3, x + 17, y + 7, 0xFFFFF5C0);
		graphics.fill(x + 1, y + 13, x + 17, y + 16, 0xFFCC8E14);
		graphics.outline(x, y + 2, 18, 15, 0xFF8C5D0A);
	}

	private void drawSearchBoxChrome(GuiGraphicsExtractor graphics) {
		if (this.searchBox == null) {
			return;
		}
		boolean focused = this.searchBox.isFocused();
		boolean hovered = this.searchBox.isHovered();
		// High-contrast dark search pill in both themes so white text is always razor-sharp
		int bg = isDarkTheme()
			? (focused ? 0xF2151822 : 0xD8141720)
			: (focused ? 0xF5211C15 : 0xE82B241C);
		int border = focused ? COLOR_BUTTER_GOLD : (hovered ? COLOR_BUTTER_GOLD_DIM : (isDarkTheme() ? DARK_CARD_BORDER : 0xFF6B5A3E));

		graphics.fill(searchFrameX, searchFrameY, searchFrameX + searchFrameW, searchFrameY + searchFrameH, bg);
		graphics.outline(searchFrameX, searchFrameY, searchFrameW, searchFrameH, border);

		// Crisp minimal magnifying glass icon (5x5 lens + diagonal handle)
		int gx = searchFrameX + 7;
		int gy = searchFrameY + 6;
		int iconColor = focused ? COLOR_BUTTER_GOLD : 0xFFDAD5C8;
		graphics.outline(gx, gy, 6, 6, iconColor);
		graphics.fill(gx + 5, gy + 5, gx + 7, gy + 7, iconColor);
		graphics.fill(gx + 6, gy + 6, gx + 8, gy + 8, iconColor);
	}

	private void drawSearchMatchCount(GuiGraphicsExtractor graphics) {
		if (this.searchBox == null || this.searchQuery.isBlank() || this.searchBox.isFocused()) {
			return;
		}
		Component countPill = Component.translatable(
			"butter.ui.search.results",
			Integer.toString(this.lastSearchMatchCount)
		);
		int pw = this.font.width(countPill);
		int px = searchFrameX + searchFrameW - 22 - pw;
		if (px > searchFrameX + 90) {
			graphics.text(this.font, countPill, px, searchFrameY + 6, 0xFFFFFFFF, true);
		}
	}

	private void renderMiniMonitor(GuiGraphicsExtractor graphics) {
		ButterMetrics metrics = ButterMetrics.getInstance();
		int fps = metrics.getCurrentFps();
		if (fps <= 0 && this.minecraft != null) {
			fps = this.minecraft.getFps();
		}
		double frameTimeMs = metrics.getAverageFrameTimeMs();
		if (frameTimeMs <= 0.0 && fps > 0) {
			frameTimeMs = 1000.0 / fps;
		}

		Component fpsLine = Component.translatable("butter.ui.mini.fps", Integer.toString(fps));
		Component ftLine = Component.translatable(
			"butter.ui.mini.frametime",
			String.format(Locale.ROOT, "%.2f", frameTimeMs)
		);

		int boxW = Math.max(98, Math.max(this.font.width(fpsLine), this.font.width(ftLine)) + 18);
		int boxH = 28;
		int boxX = this.width - boxW - 10;
		int boxY = (HEADER_HEIGHT - boxH) / 2;

		int accentColor;
		if (frameTimeMs <= 16.7) {
			accentColor = isDarkTheme() ? 0xFF4CE07A : 0xFF1F9E4A;
		} else if (frameTimeMs <= 33.3) {
			accentColor = isDarkTheme() ? COLOR_BUTTER_GOLD : 0xFFC48208;
		} else {
			accentColor = isDarkTheme() ? 0xFFFF5E5E : 0xFFD13232;
		}

		graphics.fill(boxX, boxY, boxX + boxW, boxY + boxH, cardBg(false));
		graphics.outline(boxX, boxY, boxW, boxH, cardBorder(false));
		graphics.fill(boxX, boxY, boxX + 3, boxY + boxH, accentColor);

		graphics.text(this.font, fpsLine, boxX + 8, boxY + 5, accentColor, textShadow());
		graphics.text(this.font, ftLine, boxX + 8, boxY + 16, textPrimary(), textShadow());
	}

	@Override
	public void removed() {
		commitVanillaVideoChanges();
		super.removed();
	}

	@Override
	public void onClose() {
		if (this.minecraft != null) {
			this.minecraft.gui.setScreen(this.parent);
		}
	}

	private BooleanOptionRow boolOption(
		String labelKey,
		String tooltipKey,
		Supplier<Boolean> getter,
		Consumer<Boolean> setter,
		boolean defaultValue
	) {
		return new BooleanOptionRow(labelKey, tooltipKey, getter, setter, defaultValue);
	}

	private IntSliderOptionRow intOption(
		String labelKey,
		String tooltipKey,
		int min,
		int max,
		String unitKey,
		IntSupplier getter,
		IntConsumer setter,
		int defaultValue
	) {
		return new IntSliderOptionRow(labelKey, tooltipKey, min, max, unitKey, getter, setter, defaultValue);
	}

	private DoubleSliderOptionRow doubleOption(
		String labelKey,
		String tooltipKey,
		double min,
		double max,
		DoubleSupplier getter,
		DoubleConsumer setter,
		double defaultValue
	) {
		return new DoubleSliderOptionRow(labelKey, tooltipKey, min, max, 2, null, getter, setter, defaultValue);
	}

	private DoubleSliderOptionRow doubleOption(
		String labelKey,
		String tooltipKey,
		double min,
		double max,
		int decimals,
		String unitKey,
		DoubleSupplier getter,
		DoubleConsumer setter,
		double defaultValue
	) {
		return new DoubleSliderOptionRow(labelKey, tooltipKey, min, max, decimals, unitKey, getter, setter, defaultValue);
	}

	private enum Tab {
		GENERAL("butter.tab.general", "butter.tab.general.tooltip"),
		VIDEO("butter.tab.video", "butter.tab.video.tooltip"),
		VULKAN_CHUNKS("butter.tab.vulkan_chunks", "butter.tab.vulkan_chunks.tooltip"),
		VISIBILITY("butter.tab.visibility", "butter.tab.visibility.tooltip"),
		MODPACKS_ENTITIES("butter.tab.modpacks_entities", "butter.tab.modpacks_entities.tooltip"),
		FRAME_PACING("butter.tab.frame_pacing", "butter.tab.frame_pacing.tooltip"),
		SERVER("butter.tab.server", "butter.tab.server.tooltip"),
		QUALITY("butter.tab.quality", "butter.tab.quality.tooltip"),
		LEARNING("butter.tab.learning", "butter.tab.learning.tooltip"),
		ADVANCED("butter.tab.advanced", "butter.tab.advanced.tooltip");

		/** Tabs on the tab bar: the simple ones and Advanced. */
		static final Tab[] SHOWN = {GENERAL, VIDEO, QUALITY, ADVANCED};
		/** Technical tabs, shown one after another inside Advanced. */
		static final Tab[] ADVANCED_GROUPS = {VULKAN_CHUNKS, VISIBILITY, MODPACKS_ENTITIES, FRAME_PACING, SERVER, LEARNING};

		private final String titleKey;
		private final String tooltipKey;

		Tab(String titleKey, String tooltipKey) {
			this.titleKey = titleKey;
			this.tooltipKey = tooltipKey;
		}
	}

	private void drawOptionCard(GuiGraphicsExtractor graphics, int x, int y, int w, boolean hovered, boolean modified) {
		graphics.fill(x, y + 1, x + w, y + 25, cardBg(hovered));
		graphics.outline(x, y + 1, w, 24, cardBorder(hovered));
		if (modified) {
			graphics.fill(x + 1, y + 3, x + 3, y + 23, accentGold());
		}
	}

	private void drawEllipsizedLabel(GuiGraphicsExtractor graphics, Component label, int x, int y, int maxWidth, int color) {
		String raw = label.getString();
		if (this.font.width(raw) <= maxWidth) {
			graphics.text(this.font, label, x, y, color, textShadow());
			return;
		}
		int ellipsisW = this.font.width("...");
		String clipped = this.font.plainSubstrByWidth(raw, Math.max(8, maxWidth - ellipsisW)) + "...";
		graphics.text(this.font, clipped, x, y, color, textShadow());
	}

	private void drawButterSlider(
		GuiGraphicsExtractor graphics,
		AbstractSliderButton slider,
		double fraction,
		Component message
	) {
		int x = slider.getX();
		int y = slider.getY();
		int w = slider.getWidth();
		int h = slider.getHeight();
		boolean active = slider.isActive();
		boolean focused = slider.isHoveredOrFocused();
		double clamped = Math.max(0.0, Math.min(1.0, fraction));
		boolean dark = isDarkTheme();

		int trackBg = dark ? 0xFF13151E : 0xFFE6DEC9;
		graphics.fill(x, y, x + w, y + h, trackBg);
		int fillW = (int) Math.round((w - 2) * clamped);
		if (fillW > 0) {
			int topCol = active ? (dark ? 0xFFE5AE24 : 0xFFF5C542) : (dark ? 0xFF6B5A2E : 0xFFC8BEAA);
			int botCol = active ? (dark ? 0xFFB87F0E : 0xFFE0A41C) : (dark ? 0xFF4C4021 : 0xFFB0A692);
			graphics.fillGradient(x + 1, y + 1, x + 1 + fillW, y + h - 1, topCol, botCol);
		}
		int border = focused ? accentGold() : (dark ? 0xFF383C4D : 0xFFC4B38E);
		graphics.outline(x, y, w, h, border);

		int knobX = x + 2 + (int) Math.round((w - 8) * clamped);
		int knobCol = dark ? (active ? DARK_TEXT_PRIMARY : DARK_TEXT_MUTED) : (active ? 0xFF1E1912 : LIGHT_TEXT_MUTED);
		graphics.fill(knobX, y + 2, knobX + 4, y + h - 2, knobCol);
		int msgColor = active ? textPrimary() : textMuted();
		drawCentered(graphics, message, x + w / 2, y + (h - 8) / 2, msgColor, textShadow());
	}

	private final class OptionsList extends ContainerObjectSelectionList<OptionRow> {
		OptionsList(Minecraft minecraft, int width, int height, int y, int itemHeight) {
			super(minecraft, width, height, y, itemHeight);
		}

		void clearAll() {
			this.clearEntries();
			this.setScrollAmount(0.0);
		}

		void addRow(OptionRow row) {
			this.addEntry(row);
		}

		@Override
		public int getRowWidth() {
			return Math.min(520, Math.max(220, this.width - 28));
		}

		@Override
		protected int scrollBarX() {
			return Math.min(this.getX() + this.getWidth() - 8, this.getRowRight() + 4);
		}

		@Override
		protected void extractListBackground(GuiGraphicsExtractor graphics) {
			graphics.fill(this.getX(), this.getY(), this.getX() + this.getWidth(), this.getY() + this.getHeight(), listBg());
		}

		@Override
		protected void extractListSeparators(GuiGraphicsExtractor graphics) {
			// Chrome dividers are rendered seamlessly by ButterConfigScreen.extractBackground
		}
	}

	private abstract static class OptionRow extends ContainerObjectSelectionList.Entry<OptionRow> {
		protected final List<AbstractWidget> widgets = new ArrayList<>();

		boolean isSearchable() {
			return false;
		}

		String getSearchText() {
			return "";
		}

		@Override
		public List<? extends GuiEventListener> children() {
			return widgets;
		}

		@Override
		public List<? extends NarratableEntry> narratables() {
			return widgets;
		}
	}

	private final class SectionHeaderRow extends OptionRow {
		private final Component header;

		SectionHeaderRow(Component header) {
			this.header = header;
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float delta) {
			int x = getContentX();
			int y = getContentY();
			int w = getContentWidth();

			int textW = font.width(header);
			int lineY = y + 13;
			int textX = x + 6;
			graphics.text(font, header, textX, y + 9, accentGoldBright(), textShadow());
			int ruleStart = textX + textW + 8;
			if (ruleStart < x + w - 4) {
				graphics.fill(ruleStart, lineY, x + w - 2, lineY + 1, accentGoldDim());
			}
		}
	}

	private final class EmptySearchRow extends OptionRow {
		private final Component message;

		EmptySearchRow(String rawQuery) {
			this.message = Component.translatable("butter.ui.search.empty", rawQuery);
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float delta) {
			int x = getContentX();
			int y = getContentY();
			int w = getContentWidth();
			graphics.fill(x, y + 1, x + w, y + 25, cardBg(false));
			graphics.outline(x, y + 1, w, 24, cardBorder(false));
			drawCentered(graphics, message, x + w / 2, y + 9, textMuted(), textShadow());
		}
	}

	private final class VanillaSingleOptionRow extends OptionRow {
		private final AbstractWidget widget;

		VanillaSingleOptionRow(AbstractWidget widget) {
			this.widget = widget;
			widgets.add(widget);
		}

		@Override
		boolean isSearchable() {
			return true;
		}

		@Override
		String getSearchText() {
			return normalizeSearch(widget.getMessage().getString());
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float delta) {
			int x = getContentX();
			int y = getContentY();
			int w = getContentWidth();
			drawOptionCard(graphics, x, y, w, hovered, false);
			int widgetW = Math.min(340, w - 16);
			widget.setRectangle(widgetW, 20, x + (w - widgetW) / 2, y + 3);
			widget.extractRenderState(graphics, mouseX, mouseY, delta);
		}
	}

	private final class VanillaPairOptionRow extends OptionRow {
		private final AbstractWidget left;
		private final AbstractWidget right;

		VanillaPairOptionRow(AbstractWidget left, AbstractWidget right) {
			this.left = left;
			this.right = right;
			if (left != null) {
				widgets.add(left);
			}
			if (right != null) {
				widgets.add(right);
			}
		}

		@Override
		boolean isSearchable() {
			return true;
		}

		@Override
		String getSearchText() {
			String l = left != null ? normalizeSearch(left.getMessage().getString()) : "";
			String r = right != null ? normalizeSearch(right.getMessage().getString()) : "";
			return (l + " " + r).trim();
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float delta) {
			int x = getContentX();
			int y = getContentY();
			int w = getContentWidth();
			drawOptionCard(graphics, x, y, w, hovered, false);
			int innerX = x + 6;
			int innerW = w - 12;
			int gap = 8;
			int colW = (innerW - gap) / 2;

			if (left != null) {
				left.setRectangle(colW, 20, innerX, y + 3);
				left.extractRenderState(graphics, mouseX, mouseY, delta);
			}
			if (right != null) {
				right.setRectangle(colW, 20, innerX + colW + gap, y + 3);
				right.extractRenderState(graphics, mouseX, mouseY, delta);
			}
		}
	}

	private final class ProfileRow extends OptionRow {
		private final ButterActionButton conservativeBtn;
		private final ButterActionButton balancedBtn;
		private final ButterActionButton aggressiveBtn;
		private final String searchText;

		ProfileRow() {
			this.conservativeBtn = createProfileButton(ButterProfile.CONSERVATIVE);
			this.balancedBtn = createProfileButton(ButterProfile.BALANCED);
			this.aggressiveBtn = createProfileButton(ButterProfile.AGGRESSIVE);
			widgets.add(conservativeBtn);
			widgets.add(balancedBtn);
			widgets.add(aggressiveBtn);
			this.searchText = searchableText(
				"butter.profile.row",
				"butter.profile.conservative",
				"butter.profile.balanced",
				"butter.profile.aggressive"
			);
		}

		private ButterActionButton createProfileButton(ButterProfile profile) {
			boolean selected = draft.general.profile == profile;
			return new ButterActionButton(
				0,
				0,
				96,
				20,
				profile.getDisplayNameComponent(),
				btn -> selectProfile(profile),
				Tooltip.create(profile.getDescriptionComponent()),
				selected
			);
		}

		@Override
		boolean isSearchable() {
			return true;
		}

		@Override
		String getSearchText() {
			return searchText;
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float delta) {
			int x = getContentX();
			int y = getContentY();
			int w = getContentWidth();
			drawOptionCard(graphics, x, y, w, hovered, draft.general.profile == ButterProfile.CUSTOM);

			int gap = 4;
			int btnW = Math.min(92, (w - 138) / 3);
			int startX = x + w - 8 - (btnW * 3 + gap * 2);
			drawEllipsizedLabel(
				graphics,
				Component.translatable("butter.profile.row"),
				x + 10,
				y + 9,
				Math.max(40, startX - x - 16),
				textPrimary()
			);

			conservativeBtn.setRectangle(btnW, 20, startX, y + 3);
			balancedBtn.setRectangle(btnW, 20, startX + btnW + gap, y + 3);
			aggressiveBtn.setRectangle(btnW, 20, startX + (btnW + gap) * 2, y + 3);

			conservativeBtn.extractRenderState(graphics, mouseX, mouseY, delta);
			balancedBtn.extractRenderState(graphics, mouseX, mouseY, delta);
			aggressiveBtn.extractRenderState(graphics, mouseX, mouseY, delta);
		}
	}

	/** A setting with a few named values (keys prefix.N and prefix.N.tooltip), cycled by a button. */
	private final class IntChoiceOptionRow extends OptionRow {
		private final Component label;
		private final String prefix;
		private final int count;
		private final IntSupplier getter;
		private final int defaultValue;
		private final ButterActionButton cycleButton;
		private final ButterResetButton resetButton;
		private final String searchText;

		IntChoiceOptionRow(String labelKey, String prefix, int count, IntSupplier getter, IntConsumer setter, int defaultValue) {
			this.label = Component.translatable(labelKey);
			this.prefix = prefix;
			this.count = count;
			this.getter = getter;
			this.defaultValue = defaultValue;
			this.searchText = searchableText(labelKey);
			this.cycleButton = new ButterActionButton(
				0,
				0,
				128,
				20,
				formatValue(getter.getAsInt()),
				btn -> {
					int next = (getter.getAsInt() + 1) % count;
					setter.accept(next);
					markCustomProfile();
					btn.setMessage(formatValue(next));
					btn.setTooltip(Tooltip.create(Component.translatable(prefix + "." + next + ".tooltip")));
				},
				Tooltip.create(Component.translatable(prefix + "." + getter.getAsInt() + ".tooltip")),
				false
			);
			this.resetButton = new ButterResetButton(
				0,
				0,
				22,
				20,
				btn -> {
					setter.accept(defaultValue);
					markCustomProfile();
					cycleButton.setMessage(formatValue(defaultValue));
					cycleButton.setTooltip(Tooltip.create(Component.translatable(prefix + "." + defaultValue + ".tooltip")));
				},
				Tooltip.create(Component.translatable(
					"butter.ui.reset.tooltip",
					Component.translatable(prefix + "." + defaultValue)
				))
			);
			widgets.add(cycleButton);
			widgets.add(resetButton);
		}

		private Component formatValue(int value) {
			int v = Math.floorMod(value, count);
			return Component.translatable(prefix + "." + v);
		}

		@Override
		boolean isSearchable() {
			return true;
		}

		@Override
		String getSearchText() {
			return searchText;
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float delta) {
			int x = getContentX();
			int y = getContentY();
			int w = getContentWidth();
			boolean modified = getter.getAsInt() != defaultValue;
			drawOptionCard(graphics, x, y, w, hovered, modified);

			int resetW = 22;
			int controlW = 128;
			int resetX = x + w - 8 - resetW;
			int controlX = resetX - 4 - controlW;

			drawEllipsizedLabel(graphics, label, x + 10, y + 9, Math.max(40, controlX - x - 16), textPrimary());

			cycleButton.setMessage(formatValue(getter.getAsInt()));
			cycleButton.setRectangle(controlW, 20, controlX, y + 3);
			resetButton.active = modified;
			resetButton.setRectangle(resetW, 20, resetX, y + 3);

			cycleButton.extractRenderState(graphics, mouseX, mouseY, delta);
			resetButton.extractRenderState(graphics, mouseX, mouseY, delta);
		}
	}

	private final class FpsHudModeOptionRow extends OptionRow {
		private final ButterActionButton cycleButton;
		private final ButterResetButton resetButton;
		private final String searchText;

		FpsHudModeOptionRow() {
			this.searchText = searchableText("butter.option.fps_hud_mode");
			this.cycleButton = new ButterActionButton(
				0,
				0,
				128,
				20,
				formatValue(draft.general.fpsHudMode),
				btn -> {
					FpsHudMode next = draft.general.fpsHudMode.next();
					draft.general.fpsHudMode = next;
					markCustomProfile();
					btn.setMessage(formatValue(next));
					btn.setTooltip(Tooltip.create(next.getDescriptionComponent()));
				},
				Tooltip.create(draft.general.fpsHudMode.getDescriptionComponent()),
				false
			);

			this.resetButton = new ButterResetButton(
				0,
				0,
				22,
				20,
				btn -> {
					draft.general.fpsHudMode = defaults.general.fpsHudMode;
					markCustomProfile();
					cycleButton.setMessage(formatValue(defaults.general.fpsHudMode));
					cycleButton.setTooltip(Tooltip.create(defaults.general.fpsHudMode.getDescriptionComponent()));
				},
				Tooltip.create(Component.translatable(
					"butter.ui.reset.tooltip",
					defaults.general.fpsHudMode.getDisplayNameComponent()
				))
			);

			widgets.add(cycleButton);
			widgets.add(resetButton);
		}

		private Component formatValue(FpsHudMode value) {
			return value.getDisplayNameComponent();
		}

		@Override
		boolean isSearchable() {
			return true;
		}

		@Override
		String getSearchText() {
			return searchText;
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float delta) {
			int x = getContentX();
			int y = getContentY();
			int w = getContentWidth();
			boolean modified = (draft.general.fpsHudMode != defaults.general.fpsHudMode);
			drawOptionCard(graphics, x, y, w, hovered, modified);

			int resetW = 22;
			int controlW = 128;
			int resetX = x + w - 8 - resetW;
			int controlX = resetX - 4 - controlW;

			drawEllipsizedLabel(
				graphics,
				Component.translatable("butter.option.fps_hud_mode"),
				x + 10,
				y + 9,
				Math.max(40, controlX - x - 16),
				textPrimary()
			);

			cycleButton.setMessage(formatValue(draft.general.fpsHudMode));
			cycleButton.setRectangle(controlW, 20, controlX, y + 3);
			resetButton.active = modified;
			resetButton.setRectangle(resetW, 20, resetX, y + 3);

			cycleButton.extractRenderState(graphics, mouseX, mouseY, delta);
			resetButton.extractRenderState(graphics, mouseX, mouseY, delta);
		}
	}

	private final class FpsHudPositionOptionRow extends OptionRow {
		private final ButterActionButton cycleButton;
		private final ButterResetButton resetButton;
		private final String searchText;

		FpsHudPositionOptionRow() {
			this.searchText = searchableText("butter.option.fps_hud_position", "butter.option.fps_hud_position.tooltip");
			this.cycleButton = new ButterActionButton(
				0,
				0,
				128,
				20,
				formatValue(draft.general.fpsHudPosition),
				btn -> {
					FpsHudPosition next = draft.general.fpsHudPosition.next();
					draft.general.fpsHudPosition = next;
					markCustomProfile();
					btn.setMessage(formatValue(next));
				},
				Tooltip.create(Component.translatable("butter.option.fps_hud_position.tooltip")),
				false
			);

			this.resetButton = new ButterResetButton(
				0,
				0,
				22,
				20,
				btn -> {
					draft.general.fpsHudPosition = defaults.general.fpsHudPosition;
					markCustomProfile();
					cycleButton.setMessage(formatValue(defaults.general.fpsHudPosition));
				},
				Tooltip.create(Component.translatable(
					"butter.ui.reset.tooltip",
					defaults.general.fpsHudPosition.getDisplayNameComponent()
				))
			);

			widgets.add(cycleButton);
			widgets.add(resetButton);
		}

		private Component formatValue(FpsHudPosition value) {
			return value.getDisplayNameComponent();
		}

		@Override
		boolean isSearchable() {
			return true;
		}

		@Override
		String getSearchText() {
			return searchText;
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float delta) {
			int x = getContentX();
			int y = getContentY();
			int w = getContentWidth();
			boolean modified = (draft.general.fpsHudPosition != defaults.general.fpsHudPosition);
			drawOptionCard(graphics, x, y, w, hovered, modified);

			int resetW = 22;
			int controlW = 128;
			int resetX = x + w - 8 - resetW;
			int controlX = resetX - 4 - controlW;

			drawEllipsizedLabel(
				graphics,
				Component.translatable("butter.option.fps_hud_position"),
				x + 10,
				y + 9,
				Math.max(40, controlX - x - 16),
				textPrimary()
			);

			cycleButton.setMessage(formatValue(draft.general.fpsHudPosition));
			cycleButton.setRectangle(controlW, 20, controlX, y + 3);
			resetButton.active = modified;
			resetButton.setRectangle(resetW, 20, resetX, y + 3);

			cycleButton.extractRenderState(graphics, mouseX, mouseY, delta);
			resetButton.extractRenderState(graphics, mouseX, mouseY, delta);
		}
	}

	private final class AggressivenessOptionRow extends OptionRow {
		private final ButterActionButton cycleButton;
		private final ButterResetButton resetButton;
		private final String searchText;

		AggressivenessOptionRow() {
			this.searchText = searchableText("butter.option.aggressiveness");
			this.cycleButton = new ButterActionButton(
				0,
				0,
				128,
				20,
				formatValue(draft.learning.aggressiveness),
				btn -> {
					LearningAggressiveness next = draft.learning.aggressiveness.next();
					draft.learning.aggressiveness = next;
					markCustomProfile();
					btn.setMessage(formatValue(next));
					btn.setTooltip(Tooltip.create(next.getDescriptionComponent()));
				},
				Tooltip.create(draft.learning.aggressiveness.getDescriptionComponent()),
				false
			);

			this.resetButton = new ButterResetButton(
				0,
				0,
				22,
				20,
				btn -> {
					draft.learning.aggressiveness = defaults.learning.aggressiveness;
					markCustomProfile();
					cycleButton.setMessage(formatValue(defaults.learning.aggressiveness));
					cycleButton.setTooltip(Tooltip.create(defaults.learning.aggressiveness.getDescriptionComponent()));
				},
				Tooltip.create(Component.translatable(
					"butter.ui.reset.tooltip",
					defaults.learning.aggressiveness.getDisplayNameComponent()
				))
			);

			widgets.add(cycleButton);
			widgets.add(resetButton);
		}

		private Component formatValue(LearningAggressiveness value) {
			return value.getDisplayNameComponent();
		}

		@Override
		boolean isSearchable() {
			return true;
		}

		@Override
		String getSearchText() {
			return searchText;
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float delta) {
			int x = getContentX();
			int y = getContentY();
			int w = getContentWidth();
			boolean modified = (draft.learning.aggressiveness != defaults.learning.aggressiveness);
			drawOptionCard(graphics, x, y, w, hovered, modified);

			int resetW = 22;
			int controlW = 128;
			int resetX = x + w - 8 - resetW;
			int controlX = resetX - 4 - controlW;

			drawEllipsizedLabel(
				graphics,
				Component.translatable("butter.option.aggressiveness"),
				x + 10,
				y + 9,
				Math.max(40, controlX - x - 16),
				textPrimary()
			);

			cycleButton.setMessage(formatValue(draft.learning.aggressiveness));
			cycleButton.setRectangle(controlW, 20, controlX, y + 3);
			resetButton.active = modified;
			resetButton.setRectangle(resetW, 20, resetX, y + 3);

			cycleButton.extractRenderState(graphics, mouseX, mouseY, delta);
			resetButton.extractRenderState(graphics, mouseX, mouseY, delta);
		}
	}

	private final class ActionOptionRow extends OptionRow {
		private final Component label;
		private final ButterActionButton actionButton;
		private final String searchText;

		ActionOptionRow(String labelKey, String buttonKey, String tooltipKey, Runnable onPress) {
			this.label = Component.translatable(labelKey);
			this.searchText = searchableText(labelKey, buttonKey, tooltipKey);
			this.actionButton = new ButterActionButton(
				0,
				0,
				154,
				20,
				Component.translatable(buttonKey),
				btn -> onPress.run(),
				Tooltip.create(Component.translatable(tooltipKey)),
				false
			);
			widgets.add(actionButton);
		}

		@Override
		boolean isSearchable() {
			return true;
		}

		@Override
		String getSearchText() {
			return searchText;
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float delta) {
			int x = getContentX();
			int y = getContentY();
			int w = getContentWidth();
			drawOptionCard(graphics, x, y, w, hovered, false);

			int btnW = 154;
			int btnX = x + w - 8 - btnW;
			drawEllipsizedLabel(graphics, label, x + 10, y + 9, Math.max(40, btnX - x - 16), textPrimary());

			actionButton.setRectangle(btnW, 20, btnX, y + 3);
			actionButton.extractRenderState(graphics, mouseX, mouseY, delta);
		}
	}

	private final class VulkanStatusRow extends OptionRow {
		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float delta) {
			int x = getContentX();
			int y = getContentY();
			int w = getContentWidth();
			boolean dark = isDarkTheme();

			boolean connected = ButterVulkanApi.isExternalShaderPipelineConnected();
			Component badge = Component.translatable(
				connected ? "butter.vulkan.badge.connected" : "butter.vulkan.badge.disconnected"
			);
			int badgeColor = connected ? (dark ? 0xFF55FF88 : 0xFF177D3E) : (dark ? COLOR_BUTTER_GOLD : 0xFF9E6B06);
			int bgColor = connected ? (dark ? 0x88132B1D : 0xFFDCF2E4) : (dark ? 0x88241E12 : 0xFFF9EED2);
			int borderColor = connected ? (dark ? 0xFF3A8F58 : 0xFF47A668) : (dark ? 0xFF8C6A2E : 0xFFD4A036);

			graphics.fill(x, y + 1, x + w, y + 25, bgColor);
			graphics.outline(x, y + 1, w, 24, borderColor);
			graphics.fill(x + 1, y + 3, x + 3, y + 23, badgeColor);
			graphics.text(
				font,
				Component.literal("ButterVulkanApi ").append(badge),
				x + 9,
				y + 9,
				badgeColor,
				textShadow()
			);

			Component statusText = ButterVulkanApi.getStatusComponent();
			int statusWidth = font.width(statusText);
			graphics.text(font, statusText, x + w - statusWidth - 8, y + 9, textPrimary(), textShadow());
		}
	}

	private final class ModCompatStatusRow extends OptionRow {
		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float delta) {
			int x = getContentX();
			int y = getContentY();
			int w = getContentWidth();
			boolean dark = isDarkTheme();

			ModCompatDetector detector = ModCompatDetector.getInstance();
			boolean detected = detector.hasDetectedMods();
			int labelColor = detected ? (dark ? 0xFF66CCFF : 0xFF176696) : textMuted();
			int bgColor = detected ? (dark ? 0x88132433 : 0xFFDCEEF8) : cardBg(false);
			int borderColor = detected ? (dark ? 0xFF337A9E : 0xFF5A9DC2) : cardBorder(false);

			graphics.fill(x, y + 1, x + w, y + 25, bgColor);
			graphics.outline(x, y + 1, w, 24, borderColor);
			if (detected) {
				graphics.fill(x + 1, y + 3, x + 3, y + 23, labelColor);
			}

			Component label = Component.translatable("butter.compat.status.label");
			graphics.text(font, label, x + 9, y + 9, labelColor, textShadow());

			Component statusText = detected
				? Component.translatable("butter.compat.status.detected", detector.getDetectedSummary())
				: Component.translatable("butter.compat.status.none");
			int statusWidth = font.width(statusText);
			graphics.text(font, statusText, x + w - statusWidth - 8, y + 9, textPrimary(), textShadow());
		}
	}

	private final class PipelineDiagnosticsRow extends OptionRow {
		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float delta) {
			int x = getContentX();
			int y = getContentY();
			int w = getContentWidth();
			boolean dark = isDarkTheme();

			ButterDiagnostics.Snapshot snap = ButterDiagnostics.getInstance().captureSnapshot();
			String fmt = ButterVertexFormat.getActiveModeLabel();
			int bgColor = dark ? 0x8814211A : 0xFFE2F4E8;
			int borderColor = snap.fallbacksTriggered() > 0L
				? (dark ? 0xFFCC8833 : 0xFFC98524)
				: (dark ? 0xFF3A7A50 : 0xFF47A668);

			graphics.fill(x, y + 1, x + w, y + 25, bgColor);
			graphics.outline(x, y + 1, w, 24, borderColor);
			graphics.fill(x + 1, y + 3, x + 3, y + 23, snap.fallbacksTriggered() > 0L ? 0xFFFFAA44 : (dark ? 0xFF55EE88 : 0xFF1F9E4A));

			Component label = Component.translatable("butter.pipeline.diag.label", fmt);
			graphics.text(font, label, x + 9, y + 9, dark ? 0xFF77FF99 : 0xFF16783C, textShadow());

			long visDenom = snap.visibilityCacheHits() + snap.sectionsVisited();
			int visHitPct = visDenom > 0L ? (int) Math.round((snap.visibilityCacheHits() * 100.0) / visDenom) : 0;
			Component summary = Component.translatable(
				"butter.pipeline.diag.summary",
				Long.toString(snap.sectionsRenderedByButter()),
				Long.toString(snap.multiDrawBatches()),
				Integer.toString(visHitPct),
				Integer.toString(snap.arenaActiveSegments()),
				Long.toString(snap.arenaReusedAllocations()),
				Long.toString(snap.fallbacksTriggered())
			);
			int summaryWidth = font.width(summary);
			graphics.text(font, summary, x + w - summaryWidth - 8, y + 9, textPrimary(), textShadow());
		}
	}

	private final class SubsystemDiagnosticsRow extends OptionRow {
		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float delta) {
			int x = getContentX();
			int y = getContentY();
			int w = getContentWidth();
			boolean dark = isDarkTheme();

			ButterDiagnostics.Snapshot snap = ButterDiagnostics.getInstance().captureSnapshot();
			String mesherReason = ButterTerrainMesher.getInstance().getDisableReason();
			String cullReason = ConnectedFaceOcclusionCuller.getInstance().getDisableReason();
			boolean hasDisableReason = mesherReason != null || cullReason != null;

			long transDenom = snap.translucentSortsScheduled() + snap.translucentSortsSkippedByTrigger();
			int transSkipPct = transDenom > 0L
				? (int) Math.round((snap.translucentSortsSkippedByTrigger() * 100.0) / transDenom)
				: 0;

			int bgColor = hasDisableReason ? (dark ? 0x88261E14 : 0xFFF9EED2) : (dark ? 0x88141B24 : 0xFFDCEEF8);
			int borderColor = hasDisableReason ? (dark ? 0xFFCC8833 : 0xFFC98524) : (dark ? 0xFF345E7D : 0xFF5A9DC2);
			int accentColor = hasDisableReason ? (dark ? 0xFFFFCC66 : 0xFF9E6006) : (dark ? 0xFF66CCFF : 0xFF176696);
			graphics.fill(x, y + 1, x + w, y + 25, bgColor);
			graphics.outline(x, y + 1, w, 24, borderColor);
			graphics.fill(x + 1, y + 3, x + 3, y + 23, accentColor);

			Component label = Component.translatable("butter.pipeline.subsystems.label");
			graphics.text(font, label, x + 9, y + 9, accentColor, textShadow());

			Component summary;
			if (hasDisableReason) {
				StringBuilder sb = new StringBuilder();
				if (mesherReason != null) {
					sb.append("mesher=").append(mesherReason);
				}
				if (cullReason != null) {
					if (sb.length() > 0) {
						sb.append(" | ");
					}
					sb.append("cull=").append(cullReason);
				}
				summary = Component.literal(sb.toString());
			} else {
				summary = Component.translatable(
					"butter.pipeline.subsystems.summary",
					Long.toString(snap.meshedSections()),
					Long.toString(snap.culledBlockFaces()),
					Integer.toString(transSkipPct),
					Long.toString(snap.culledBlockEntities()),
					Long.toString(snap.throttledEntities()),
					Long.toString(snap.skippedParticleUpdates()),
					Long.toString(snap.skippedAnimatedSprites()),
					Long.toString(snap.debouncedSectionRebuilds())
				);
			}
			int summaryWidth = font.width(summary);
			graphics.text(
				font,
				summary,
				x + w - summaryWidth - 8,
				y + 9,
				hasDisableReason ? (dark ? 0xFFFFDDAA : 0xFF7A4B04) : textPrimary(),
				textShadow()
			);
		}
	}

	private final class BooleanOptionRow extends OptionRow {
		private final Component label;
		private final Supplier<Boolean> getter;
		private final Consumer<Boolean> setter;
		private final boolean defaultValue;
		private final ButterToggleButton toggleButton;
		private final ButterResetButton resetButton;
		private final String searchText;

		BooleanOptionRow(
			String labelKey,
			String tooltipKey,
			Supplier<Boolean> getter,
			Consumer<Boolean> setter,
			boolean defaultValue
		) {
			this.label = Component.translatable(labelKey);
			this.getter = getter;
			this.setter = setter;
			this.defaultValue = defaultValue;
			this.searchText = searchableText(labelKey, tooltipKey);

			this.toggleButton = new ButterToggleButton(
				0,
				0,
				128,
				20,
				getter,
				btn -> {
					boolean next = !getter.get();
					setter.accept(next);
					markCustomProfile();
				},
				Tooltip.create(Component.translatable(tooltipKey))
			);

			this.resetButton = new ButterResetButton(
				0,
				0,
				22,
				20,
				btn -> {
					setter.accept(defaultValue);
					markCustomProfile();
				},
				Tooltip.create(Component.translatable(
					"butter.ui.reset.tooltip",
					Component.translatable(defaultValue ? "butter.ui.on" : "butter.ui.off")
				))
			);

			widgets.add(toggleButton);
			widgets.add(resetButton);
		}

		@Override
		boolean isSearchable() {
			return true;
		}

		@Override
		String getSearchText() {
			return searchText;
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float delta) {
			int x = getContentX();
			int y = getContentY();
			int w = getContentWidth();
			boolean modified = (getter.get() != defaultValue);
			drawOptionCard(graphics, x, y, w, hovered, modified);

			int resetW = 22;
			int controlW = 128;
			int resetX = x + w - 8 - resetW;
			int controlX = resetX - 4 - controlW;

			drawEllipsizedLabel(graphics, label, x + 10, y + 9, Math.max(40, controlX - x - 16), textPrimary());

			toggleButton.setRectangle(controlW, 20, controlX, y + 3);
			resetButton.active = modified;
			resetButton.setRectangle(resetW, 20, resetX, y + 3);

			toggleButton.extractRenderState(graphics, mouseX, mouseY, delta);
			resetButton.extractRenderState(graphics, mouseX, mouseY, delta);
		}
	}

	private final class IntSliderOptionRow extends OptionRow {
		private final Component label;
		private final IntSupplier getter;
		private final int defaultValue;
		private final IntSlider slider;
		private final ButterResetButton resetButton;
		private final String searchText;

		IntSliderOptionRow(
			String labelKey,
			String tooltipKey,
			int min,
			int max,
			String unitKey,
			IntSupplier getter,
			IntConsumer setter,
			int defaultValue
		) {
			this.label = Component.translatable(labelKey);
			this.getter = getter;
			this.defaultValue = defaultValue;
			this.searchText = searchableText(labelKey, tooltipKey);
			this.slider = new IntSlider(0, 0, 128, 20, min, max, unitKey, getter, value -> {
				setter.accept(value);
				markCustomProfile();
			});
			this.slider.setTooltip(Tooltip.create(Component.translatable(tooltipKey)));

			Component defaultText = unitKey != null
				? Component.translatable(unitKey, Integer.toString(defaultValue))
				: Component.literal(Integer.toString(defaultValue));
			this.resetButton = new ButterResetButton(
				0,
				0,
				22,
				20,
				btn -> {
					setter.accept(defaultValue);
					markCustomProfile();
					slider.syncFromValue(defaultValue);
				},
				Tooltip.create(Component.translatable("butter.ui.reset.tooltip", defaultText))
			);

			widgets.add(slider);
			widgets.add(resetButton);
		}

		@Override
		boolean isSearchable() {
			return true;
		}

		@Override
		String getSearchText() {
			return searchText;
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float delta) {
			int x = getContentX();
			int y = getContentY();
			int w = getContentWidth();
			boolean modified = (getter.getAsInt() != defaultValue);
			drawOptionCard(graphics, x, y, w, hovered, modified);

			int resetW = 22;
			int controlW = 128;
			int resetX = x + w - 8 - resetW;
			int controlX = resetX - 4 - controlW;

			drawEllipsizedLabel(graphics, label, x + 10, y + 9, Math.max(40, controlX - x - 16), textPrimary());

			slider.setRectangle(controlW, 20, controlX, y + 3);
			resetButton.active = modified;
			resetButton.setRectangle(resetW, 20, resetX, y + 3);

			slider.extractRenderState(graphics, mouseX, mouseY, delta);
			resetButton.extractRenderState(graphics, mouseX, mouseY, delta);
		}
	}

	private final class DoubleSliderOptionRow extends OptionRow {
		private final Component label;
		private final DoubleSupplier getter;
		private final double defaultValue;
		private final DoubleSlider slider;
		private final ButterResetButton resetButton;
		private final String searchText;

		DoubleSliderOptionRow(
			String labelKey,
			String tooltipKey,
			double min,
			double max,
			int decimals,
			String unitKey,
			DoubleSupplier getter,
			DoubleConsumer setter,
			double defaultValue
		) {
			this.label = Component.translatable(labelKey);
			this.getter = getter;
			this.defaultValue = defaultValue;
			this.searchText = searchableText(labelKey, tooltipKey);
			this.slider = new DoubleSlider(0, 0, 128, 20, min, max, decimals, unitKey, getter, value -> {
				setter.accept(value);
				markCustomProfile();
			});
			this.slider.setTooltip(Tooltip.create(Component.translatable(tooltipKey)));

			String formattedDefault = String.format(Locale.ROOT, "%." + decimals + "f", defaultValue);
			Component defaultText = unitKey != null
				? Component.translatable(unitKey, formattedDefault)
				: Component.literal(formattedDefault);
			this.resetButton = new ButterResetButton(
				0,
				0,
				22,
				20,
				btn -> {
					setter.accept(defaultValue);
					markCustomProfile();
					slider.syncFromValue(defaultValue);
				},
				Tooltip.create(Component.translatable("butter.ui.reset.tooltip", defaultText))
			);

			widgets.add(slider);
			widgets.add(resetButton);
		}

		@Override
		boolean isSearchable() {
			return true;
		}

		@Override
		String getSearchText() {
			return searchText;
		}

		@Override
		public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float delta) {
			int x = getContentX();
			int y = getContentY();
			int w = getContentWidth();
			boolean modified = (Math.abs(getter.getAsDouble() - defaultValue) > 0.004);
			drawOptionCard(graphics, x, y, w, hovered, modified);

			int resetW = 22;
			int controlW = 128;
			int resetX = x + w - 8 - resetW;
			int controlX = resetX - 4 - controlW;

			drawEllipsizedLabel(graphics, label, x + 10, y + 9, Math.max(40, controlX - x - 16), textPrimary());

			slider.setRectangle(controlW, 20, controlX, y + 3);
			resetButton.active = modified;
			resetButton.setRectangle(resetW, 20, resetX, y + 3);

			slider.extractRenderState(graphics, mouseX, mouseY, delta);
			resetButton.extractRenderState(graphics, mouseX, mouseY, delta);
		}
	}

	private final class ButterActionButton extends Button {
		private final boolean primary;
		private final boolean forceDarkGlass;

		ButterActionButton(
			int x,
			int y,
			int width,
			int height,
			Component message,
			OnPress onPress,
			Tooltip tooltip,
			boolean primary
		) {
			this(x, y, width, height, message, onPress, tooltip, primary, false);
		}

		ButterActionButton(
			int x,
			int y,
			int width,
			int height,
			Component message,
			OnPress onPress,
			Tooltip tooltip,
			boolean primary,
			boolean forceDarkGlass
		) {
			super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
			this.primary = primary;
			this.forceDarkGlass = forceDarkGlass;
			if (tooltip != null) {
				setTooltip(tooltip);
			}
		}

		@Override
		protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
			int x = getX();
			int y = getY();
			int w = getWidth();
			int h = getHeight();
			boolean hovered = isHoveredOrFocused() && isActive();
			boolean dark = forceDarkGlass || isDarkTheme();

			int textColor;
			boolean shadow;
			if (primary) {
				int top = hovered ? 0xFFF5C542 : (dark ? 0xFFC89116 : 0xFFE5AE24);
				int bot = hovered ? 0xFFD99E1A : (dark ? 0xFF9C6C0C : 0xFFC88F14);
				graphics.fillGradient(x, y, x + w, y + h, top, bot);
				graphics.outline(x, y, w, h, hovered ? COLOR_BUTTER_GOLD_BRIGHT : accentGold());
				textColor = dark ? DARK_TEXT_PRIMARY : 0xFF1C1406;
				shadow = dark;
			} else if (dark) {
				int bg = !isActive() ? 0x8814161E : (hovered ? 0xEE2A2E3D : 0xCC1C1F2B);
				int border = !isActive() ? 0xFF232632 : (hovered ? COLOR_BUTTER_GOLD : 0xFF3A3E50);
				graphics.fill(x, y, x + w, y + h, bg);
				graphics.outline(x, y, w, h, border);
				textColor = forceDarkGlass ? 0xFFFFFFFF : (!isActive() ? DARK_TEXT_MUTED : DARK_TEXT_PRIMARY);
				shadow = true;
			} else {
				int bg = !isActive() ? 0xAAE3DAC7 : (hovered ? 0xFFFFF8E7 : 0xF2EFE6D5);
				int border = !isActive() ? 0xFFD4C9B2 : (hovered ? accentGold() : 0xFFC4B38E);
				graphics.fill(x, y, x + w, y + h, bg);
				graphics.outline(x, y, w, h, border);
				textColor = !isActive() ? LIGHT_TEXT_MUTED : LIGHT_TEXT_PRIMARY;
				shadow = false;
			}

			String raw = getMessage().getString();
			if (font.width(raw) > w - 10) {
				int ellipsisW = font.width("...");
				String clipped = font.plainSubstrByWidth(raw, Math.max(8, w - 10 - ellipsisW)) + "...";
				drawCentered(graphics, clipped, x + w / 2, y + (h - 8) / 2, textColor, shadow);
			} else {
				drawCentered(graphics, getMessage(), x + w / 2, y + (h - 8) / 2, textColor, shadow);
			}
		}
	}

	private final class ButterThemeToggleButton extends Button {
		ButterThemeToggleButton(int x, int y, int width, int height) {
			super(
				x,
				y,
				width,
				height,
				Component.empty(),
				btn -> toggleThemeMode(),
				DEFAULT_NARRATION
			);
			setTooltip(Tooltip.create(Component.translatable(
				isDarkTheme() ? "butter.ui.theme.to_light" : "butter.ui.theme.to_dark"
			)));
		}

		@Override
		protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
			int x = getX();
			int y = getY();
			int w = getWidth();
			int h = getHeight();
			boolean dark = isDarkTheme();
			boolean hovered = isHoveredOrFocused();

			int bg = dark
				? (hovered ? 0xEE282C3C : 0xCC191C26)
				: (hovered ? 0xFFFFF8E2 : 0xF2EFE6D5);
			int border = hovered ? accentGold() : (dark ? 0xFF3A3E50 : 0xFFC4B38E);
			graphics.fill(x, y, x + w, y + h, bg);
			graphics.outline(x, y, w, h, border);

			int ox = x + (w - 10) / 2;
			int oy = y + (h - 10) / 2;
			if (dark) {
				// Crescent Moon + two stars for Dark Mode
				graphics.fill(ox + 3, oy + 1, ox + 7, oy + 2, 0xFFFFE58A);
				graphics.fill(ox + 2, oy + 2, ox + 5, oy + 3, 0xFFFFE58A);
				graphics.fill(ox + 1, oy + 3, ox + 4, oy + 7, 0xFFFFE58A);
				graphics.fill(ox + 2, oy + 7, ox + 6, oy + 8, 0xFFFFE58A);
				graphics.fill(ox + 3, oy + 8, ox + 8, oy + 9, 0xFFF5C542);
				graphics.fill(ox + 6, oy + 7, ox + 9, oy + 8, 0xFFF5C542);
				graphics.fill(ox + 7, oy + 2, ox + 8, oy + 3, 0xFFFFF8E7);
				graphics.fill(ox + 8, oy + 4, ox + 9, oy + 5, 0xCCFFF8E7);
			} else {
				// Golden Sun + 8 rays for Light Mode
				int rayCol = 0xFFD48806;
				graphics.fill(ox + 3, oy + 3, ox + 7, oy + 7, 0xFFF5B722);
				graphics.fill(ox + 4, oy + 4, ox + 6, oy + 6, 0xFFFFE885);
				graphics.fill(ox + 4, oy + 1, ox + 6, oy + 2, rayCol);
				graphics.fill(ox + 4, oy + 8, ox + 6, oy + 9, rayCol);
				graphics.fill(ox + 1, oy + 4, ox + 2, oy + 6, rayCol);
				graphics.fill(ox + 8, oy + 4, ox + 9, oy + 6, rayCol);
				graphics.fill(ox + 2, oy + 2, ox + 3, oy + 3, rayCol);
				graphics.fill(ox + 7, oy + 2, ox + 8, oy + 3, rayCol);
				graphics.fill(ox + 2, oy + 7, ox + 3, oy + 8, rayCol);
				graphics.fill(ox + 7, oy + 7, ox + 8, oy + 8, rayCol);
			}
		}
	}

	private final class ButterTabButton extends Button {
		private final boolean selected;

		ButterTabButton(
			int x,
			int y,
			int width,
			int height,
			Component message,
			OnPress onPress,
			Tooltip tooltip,
			boolean selected
		) {
			super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
			this.selected = selected;
			if (tooltip != null) {
				setTooltip(tooltip);
			}
		}

		@Override
		protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
			int x = getX();
			int y = getY();
			int w = getWidth();
			int h = getHeight();
			boolean hovered = isHoveredOrFocused();
			boolean dark = isDarkTheme();

			if (selected) {
				graphics.fill(x, y, x + w, y + h, accentGoldTint());
				graphics.outline(x, y, w, h, accentGoldDim());
				graphics.fill(x, y + 2, x + 3, y + h - 2, accentGold());
			} else if (hovered) {
				graphics.fill(x, y, x + w, y + h, dark ? 0xCC212430 : 0xE8FBF4E3);
				graphics.outline(x, y, w, h, cardBorder(true));
			} else {
				graphics.fill(x, y, x + w, y + h, dark ? 0x77161822 : 0x77E8DEC8);
			}

			int textColor = selected ? accentGoldBright() : (hovered ? textPrimary() : textMuted());
			if (usingSidebar) {
				drawEllipsizedLabel(graphics, getMessage(), x + 10, y + (h - 8) / 2, w - 14, textColor);
			} else {
				String raw = getMessage().getString();
				if (font.width(raw) > w - 8) {
					int ellipsisW = font.width("...");
					String clipped = font.plainSubstrByWidth(raw, Math.max(8, w - 8 - ellipsisW)) + "...";
					drawCentered(graphics, clipped, x + w / 2, y + (h - 8) / 2, textColor, textShadow());
				} else {
					drawCentered(graphics, getMessage(), x + w / 2, y + (h - 8) / 2, textColor, textShadow());
				}
			}
		}
	}

	private final class ButterToggleButton extends Button {
		private final Supplier<Boolean> stateSupplier;

		ButterToggleButton(
			int x,
			int y,
			int width,
			int height,
			Supplier<Boolean> stateSupplier,
			OnPress onPress,
			Tooltip tooltip
		) {
			super(x, y, width, height, Component.empty(), onPress, DEFAULT_NARRATION);
			this.stateSupplier = stateSupplier;
			if (tooltip != null) {
				setTooltip(tooltip);
			}
			refreshNarrationLabel();
		}

		private void refreshNarrationLabel() {
			boolean on = Boolean.TRUE.equals(stateSupplier.get());
			setMessage(Component.translatable(on ? "butter.ui.on" : "butter.ui.off"));
		}

		@Override
		protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
			boolean enabled = Boolean.TRUE.equals(stateSupplier.get());
			refreshNarrationLabel();
			int x = getX();
			int y = getY();
			int w = getWidth();
			int h = getHeight();
			boolean hovered = isHoveredOrFocused();
			boolean dark = isDarkTheme();

			int bg;
			int border;
			int textColor;
			if (dark) {
				bg = enabled ? (hovered ? 0xDD1F422D : 0xCC173323) : (hovered ? 0xDD252836 : 0xCC181B24);
				border = hovered ? COLOR_BUTTER_GOLD : (enabled ? 0xFF39A866 : 0xFF383C4D);
				textColor = enabled ? 0xFF70F5A3 : DARK_TEXT_MUTED;
			} else {
				bg = enabled ? (hovered ? 0xFFCCEBD8 : 0xFFDCF2E4) : (hovered ? 0xFFF3EBD8 : 0xFFE8DFCD);
				border = hovered ? accentGold() : (enabled ? 0xFF2E9E5B : 0xFFC4B38E);
				textColor = enabled ? 0xFF146636 : LIGHT_TEXT_MUTED;
			}
			graphics.fill(x, y, x + w, y + h, bg);
			graphics.outline(x, y, w, h, border);

			graphics.text(font, getMessage(), x + 10, y + (h - 8) / 2, textColor, textShadow());

			// Modern pill switch
			int swW = 30;
			int swH = 12;
			int sx = x + w - swW - 6;
			int sy = y + (h - swH) / 2;
			int trackCol = enabled ? COLOR_TOGGLE_ON : (dark ? COLOR_TOGGLE_OFF : 0xFFB8AA90);
			int trackBorder = enabled ? 0xFF55DF8D : (dark ? 0xFF4A4E61 : 0xFF9C8F77);
			graphics.fill(sx, sy, sx + swW, sy + swH, trackCol);
			graphics.outline(sx, sy, swW, swH, trackBorder);
			int knobX = enabled ? (sx + swW - 10) : (sx + 2);
			graphics.fill(knobX, sy + 2, knobX + 8, sy + swH - 2, DARK_TEXT_PRIMARY);
		}
	}

	private final class ButterResetButton extends Button {
		ButterResetButton(int x, int y, int width, int height, OnPress onPress, Tooltip tooltip) {
			super(x, y, width, height, Component.literal("↺"), onPress, DEFAULT_NARRATION);
			if (tooltip != null) {
				setTooltip(tooltip);
			}
		}

		@Override
		protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
			int x = getX();
			int y = getY();
			int w = getWidth();
			int h = getHeight();
			boolean canReset = isActive();
			boolean hovered = isHoveredOrFocused() && canReset;
			boolean dark = isDarkTheme();

			int bg;
			int border;
			int glyphColor;
			if (dark) {
				bg = !canReset ? 0x6614161D : (hovered ? 0xDD2E281B : 0xCC1B1E28);
				border = !canReset ? 0xFF242733 : (hovered ? COLOR_BUTTER_GOLD : DARK_CARD_BORDER_HOVER);
				glyphColor = !canReset ? 0xFF4B4F5E : (hovered ? COLOR_BUTTER_GOLD_BRIGHT : COLOR_BUTTER_GOLD);
			} else {
				bg = !canReset ? 0x88E5DCC9 : (hovered ? 0xFFFDF2CE : 0xF2EFE6D5);
				border = !canReset ? 0xFFD5CBB5 : (hovered ? accentGold() : 0xFFC9A64D);
				glyphColor = !canReset ? 0xFFB8AF9C : (hovered ? 0xFF7D5204 : 0xFFA67008);
			}

			graphics.fill(x, y, x + w, y + h, bg);
			graphics.outline(x, y, w, h, border);
			drawCentered(graphics, getMessage(), x + w / 2, y + (h - 8) / 2, glyphColor, textShadow());
		}
	}

	private final class IntSlider extends AbstractSliderButton {
		private final int min;
		private final int max;
		private final String unitKey;
		private final IntSupplier getter;
		private final IntConsumer setter;

		IntSlider(
			int x,
			int y,
			int width,
			int height,
			int min,
			int max,
			String unitKey,
			IntSupplier getter,
			IntConsumer setter
		) {
			super(x, y, width, height, Component.empty(), normalize(getter.getAsInt(), min, max));
			this.min = min;
			this.max = max;
			this.unitKey = unitKey;
			this.getter = getter;
			this.setter = setter;
			updateMessage();
		}

		private static double normalize(int value, int min, int max) {
			if (max <= min) {
				return 0.0;
			}
			return Math.max(0.0, Math.min(1.0, (double) (value - min) / (double) (max - min)));
		}

		private int denormalize() {
			return (int) Math.round(min + this.value * (max - min));
		}

		void syncFromValue(int current) {
			this.value = normalize(current, min, max);
			updateMessage();
		}

		@Override
		public void extractWidgetRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
			drawButterSlider(graphics, this, this.value, getMessage());
			handleCursor(graphics);
		}

		@Override
		protected void updateMessage() {
			String num = Integer.toString(getter.getAsInt());
			setMessage(unitKey != null ? Component.translatable(unitKey, num) : Component.literal(num));
		}

		@Override
		protected void applyValue() {
			setter.accept(denormalize());
		}
	}

	private final class DoubleSlider extends AbstractSliderButton {
		private final double min;
		private final double max;
		private final int decimals;
		private final String unitKey;
		private final DoubleSupplier getter;
		private final DoubleConsumer setter;

		DoubleSlider(
			int x,
			int y,
			int width,
			int height,
			double min,
			double max,
			int decimals,
			String unitKey,
			DoubleSupplier getter,
			DoubleConsumer setter
		) {
			super(x, y, width, height, Component.empty(), normalize(getter.getAsDouble(), min, max));
			this.min = min;
			this.max = max;
			this.decimals = decimals;
			this.unitKey = unitKey;
			this.getter = getter;
			this.setter = setter;
			updateMessage();
		}

		private static double normalize(double value, double min, double max) {
			if (max <= min) {
				return 0.0;
			}
			return Math.max(0.0, Math.min(1.0, (value - min) / (max - min)));
		}

		private double denormalize() {
			double scale = Math.pow(10.0, decimals);
			double raw = min + this.value * (max - min);
			return Math.round(raw * scale) / scale;
		}

		void syncFromValue(double current) {
			this.value = normalize(current, min, max);
			updateMessage();
		}

		@Override
		public void extractWidgetRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
			drawButterSlider(graphics, this, this.value, getMessage());
			handleCursor(graphics);
		}

		@Override
		protected void updateMessage() {
			String num = String.format(Locale.ROOT, "%." + decimals + "f", getter.getAsDouble());
			setMessage(unitKey != null ? Component.translatable(unitKey, num) : Component.literal(num));
		}

		@Override
		protected void applyValue() {
			setter.accept(denormalize());
		}
	}
}
