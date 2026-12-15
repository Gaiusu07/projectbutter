package com.butter.config;

import com.butter.core.ButterClientMod;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Thread-safe typed manager for loading, validating, reloading, and saving {@code config/butter.json}.
 */
public final class ButterConfigManager {
	private static final Gson GSON = new GsonBuilder()
		.setPrettyPrinting()
		.disableHtmlEscaping()
		.create();

	private static final Path CONFIG_PATH = FabricLoader.getInstance().getConfigDir().resolve("butter.json");
	private static final List<Consumer<ButterConfig>> LISTENERS = new CopyOnWriteArrayList<>();

	private static volatile ButterConfig current = ButterConfig.createDefault();

	private ButterConfigManager() {
	}

	public static Path getConfigPath() {
		return CONFIG_PATH;
	}

	public static ButterConfig get() {
		return current;
	}

	/**
	 * Loads configuration from disk, creating defaults if missing or recovering from malformed JSON.
	 */
	public static synchronized ButterConfig load() {
		if (!Files.exists(CONFIG_PATH)) {
			current = ButterConfig.createDefault();
			save();
			notifyListeners();
			return current;
		}

		try (Reader reader = Files.newBufferedReader(CONFIG_PATH, StandardCharsets.UTF_8)) {
			ButterConfig loaded = GSON.fromJson(reader, ButterConfig.class);
			if (loaded == null) {
				ButterClientMod.LOGGER.warn("[Butter] Empty config file at {}, restoring defaults.", CONFIG_PATH);
				current = ButterConfig.createDefault();
			} else {
				loaded.sanitize();
				current = loaded;
			}
		} catch (IOException | JsonParseException e) {
			ButterClientMod.LOGGER.error("[Butter] Failed to read Butter config at {}, falling back to defaults.", CONFIG_PATH, e);
			current = ButterConfig.createDefault();
		}

		save();
		notifyListeners();
		return current;
	}

	/**
	 * Re-reads configuration from disk and notifies registered listeners.
	 */
	public static synchronized ButterConfig reload() {
		return load();
	}

	/**
	 * Persists the current in-memory configuration to {@code config/butter.json}.
	 */
	public static synchronized void save() {
		current.sanitize();
		try {
			Path parent = CONFIG_PATH.getParent();
			if (parent != null) {
				Files.createDirectories(parent);
			}
			try (Writer writer = Files.newBufferedWriter(CONFIG_PATH, StandardCharsets.UTF_8)) {
				GSON.toJson(current, writer);
			}
		} catch (IOException e) {
			ButterClientMod.LOGGER.error("[Butter] Failed to save Butter config to {}.", CONFIG_PATH, e);
		}
	}

	/**
	 * Applies an edited configuration snapshot, saves automatically, and notifies listeners.
	 */
	public static synchronized void applyAndSave(ButterConfig updated) {
		Objects.requireNonNull(updated, "updated config must not be null");
		current = updated.copy();
		save();
		notifyListeners();
	}

	/**
	 * Applies a preset profile to the active configuration and saves immediately.
	 */
	public static synchronized void applyProfileAndSave(ButterProfile profile) {
		ButterConfig next = current.copy();
		next.applyProfile(profile);
		current = next;
		save();
		notifyListeners();
	}

	/**
	 * Restores factory defaults, saves to disk, and notifies listeners.
	 */
	public static synchronized ButterConfig resetToDefaultsAndSave() {
		current = ButterConfig.createDefault();
		save();
		notifyListeners();
		return current;
	}

	public static void addListener(Consumer<ButterConfig> listener) {
		LISTENERS.add(Objects.requireNonNull(listener, "listener must not be null"));
	}

	private static void notifyListeners() {
		ButterConfig snapshot = current;
		for (Consumer<ButterConfig> listener : LISTENERS) {
			try {
				listener.accept(snapshot);
			} catch (Exception e) {
				ButterClientMod.LOGGER.error("Error notifying config listener.", e);
			}
		}
	}
}
