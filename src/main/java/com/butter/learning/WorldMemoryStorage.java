package com.butter.learning;

import com.butter.core.ButterClientMod;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.server.IntegratedServer;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Persists learned per-world and per-dimension scene weights in {@code config/butter-memory/}.
 */
public final class WorldMemoryStorage {
	private static final int MAX_CONTEXTS_PER_FILE = 512;
	private static final Gson GSON = new GsonBuilder()
		.setPrettyPrinting()
		.disableHtmlEscaping()
		.create();

	private static final Path MEMORY_ROOT =
		FabricLoader.getInstance().getConfigDir().resolve("butter-memory");

	private WorldMemoryStorage() {
	}

	public static Path getMemoryRoot() {
		return MEMORY_ROOT;
	}

	/**
	 * Derives a filesystem-safe world identifier for singleplayer saves or multiplayer servers.
	 */
	public static String resolveWorldKey(Minecraft client) {
		if (client == null) {
			return "default-world";
		}
		try {
			IntegratedServer integrated = client.getSingleplayerServer();
			if (integrated != null && integrated.getWorldData() != null) {
				String levelName = integrated.getWorldData().getLevelName();
				if (levelName != null && !levelName.isBlank()) {
					return "sp_" + sanitizeSegment(levelName);
				}
			}
			ServerData server = client.getCurrentServer();
			if (server != null && server.ip != null && !server.ip.isBlank()) {
				return "mp_" + sanitizeSegment(server.ip);
			}
		} catch (Exception e) {
			ButterClientMod.LOGGER.warn("[Butter] Failed to resolve world key safely, using fallback.", e);
		}
		return "local_session";
	}

	public static Path resolveMemoryFile(String worldKey, String dimensionId) {
		String safeWorld = sanitizeSegment(worldKey);
		String safeDim = sanitizeSegment(dimensionId);
		return MEMORY_ROOT.resolve(safeWorld).resolve(safeDim + ".json");
	}

	public static WorldMemoryData load(String worldKey, String dimensionId) {
		Path path = resolveMemoryFile(worldKey, dimensionId);
		if (!Files.exists(path)) {
			return new WorldMemoryData(worldKey, dimensionId);
		}
		try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			WorldMemoryData loaded = GSON.fromJson(reader, WorldMemoryData.class);
			if (loaded == null) {
				return new WorldMemoryData(worldKey, dimensionId);
			}
			loaded.sanitize(worldKey, dimensionId);
			return loaded;
		} catch (Exception e) {
			ButterClientMod.LOGGER.warn("[Butter] Failed to read world memory at {}, starting fresh.", path, e);
			return new WorldMemoryData(worldKey, dimensionId);
		}
	}

	public static void save(WorldMemoryData data) {
		if (data == null || data.worldKey == null || data.dimensionId == null) {
			return;
		}
		data.sanitize(data.worldKey, data.dimensionId);
		Path path = resolveMemoryFile(data.worldKey, data.dimensionId);
		Path tempPath = path.resolveSibling(path.getFileName().toString() + ".tmp");
		try {
			Path parent = path.getParent();
			if (parent != null) {
				Files.createDirectories(parent);
			}
			try (Writer writer = Files.newBufferedWriter(tempPath, StandardCharsets.UTF_8)) {
				GSON.toJson(data, writer);
			}
			try {
				Files.move(tempPath, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException ignored) {
				Files.move(tempPath, path, StandardCopyOption.REPLACE_EXISTING);
			}
		} catch (Exception e) {
			ButterClientMod.LOGGER.warn("[Butter] Failed to save world memory to {}.", path, e);
			try {
				Files.deleteIfExists(tempPath);
			} catch (IOException ignored) {
			}
		}
	}

	public static boolean deleteWorldMemory(String worldKey) {
		if (worldKey == null || worldKey.isBlank()) {
			return false;
		}
		Path worldDir = MEMORY_ROOT.resolve(sanitizeSegment(worldKey));
		if (!Files.exists(worldDir)) {
			return true;
		}
		try (Stream<Path> walk = Files.walk(worldDir)) {
			walk.sorted(Comparator.reverseOrder()).forEach(path -> {
				try {
					Files.deleteIfExists(path);
				} catch (Exception e) {
					ButterClientMod.LOGGER.warn("[Butter] Could not delete world memory file {}", path, e);
				}
			});
			return true;
		} catch (Exception e) {
			ButterClientMod.LOGGER.warn("[Butter] Failed to delete world memory directory {}", worldDir, e);
			return false;
		}
	}

	public static String sanitizeSegment(String raw) {
		if (raw == null || raw.isBlank()) {
			return "unknown";
		}
		String sanitized = raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+", "_");
		if (sanitized.length() > 64) {
			sanitized = sanitized.substring(0, 64);
		}
		return sanitized.isEmpty() ? "unknown" : sanitized;
	}

	public static final class WorldMemoryData {
		public int schemaVersion = 1;
		public String worldKey;
		public String dimensionId;
		public Map<String, ContextMemoryEntry> contexts = new HashMap<>();

		public WorldMemoryData() {
		}

		public WorldMemoryData(String worldKey, String dimensionId) {
			this.worldKey = worldKey;
			this.dimensionId = dimensionId;
		}

		public WorldMemoryData deepCopy() {
			WorldMemoryData copy = new WorldMemoryData(this.worldKey, this.dimensionId);
			copy.schemaVersion = this.schemaVersion;
			if (this.contexts != null) {
				for (Map.Entry<String, ContextMemoryEntry> entry : this.contexts.entrySet()) {
					if (entry.getKey() != null && entry.getValue() != null) {
						copy.contexts.put(entry.getKey(), entry.getValue().copy());
					}
				}
			}
			return copy;
		}

		public void sanitize(String fallbackWorldKey, String fallbackDimensionId) {
			if (worldKey == null || worldKey.isBlank()) {
				worldKey = fallbackWorldKey;
			}
			if (dimensionId == null || dimensionId.isBlank()) {
				dimensionId = fallbackDimensionId;
			}
			if (contexts == null) {
				contexts = new HashMap<>();
			}
			int actionCount = LearningAction.values().length;
			for (ContextMemoryEntry entry : contexts.values()) {
				if (entry != null) {
					entry.sanitize(actionCount);
				}
			}
			evictIfNeeded();
		}

		public void evictIfNeeded() {
			if (contexts.size() <= MAX_CONTEXTS_PER_FILE) {
				return;
			}
			while (contexts.size() > MAX_CONTEXTS_PER_FILE) {
				String oldestKey = null;
				long oldestTime = Long.MAX_VALUE;
				for (Map.Entry<String, ContextMemoryEntry> entry : contexts.entrySet()) {
					long ts = entry.getValue() != null ? entry.getValue().lastUsedEpochMs : 0L;
					if (ts < oldestTime) {
						oldestTime = ts;
						oldestKey = entry.getKey();
					}
				}
				if (oldestKey != null) {
					contexts.remove(oldestKey);
				} else {
					break;
				}
			}
		}
	}

	public static final class ContextMemoryEntry {
		public double[] qValues = new double[LearningAction.values().length];
		public int[] actionCounts = new int[LearningAction.values().length];
		public int totalVisits = 0;
		public double baselineAvgMs = 0.0;
		public double baselineOnePercentLowMs = 0.0;
		public long lastUsedEpochMs = 0L;

		public ContextMemoryEntry copy() {
			ContextMemoryEntry copy = new ContextMemoryEntry();
			copy.qValues = this.qValues != null ? this.qValues.clone() : new double[LearningAction.values().length];
			copy.actionCounts = this.actionCounts != null ? this.actionCounts.clone() : new int[LearningAction.values().length];
			copy.totalVisits = this.totalVisits;
			copy.baselineAvgMs = this.baselineAvgMs;
			copy.baselineOnePercentLowMs = this.baselineOnePercentLowMs;
			copy.lastUsedEpochMs = this.lastUsedEpochMs;
			return copy;
		}

		public void sanitize(int actionLen) {
			if (qValues == null || qValues.length != actionLen) {
				double[] next = new double[actionLen];
				if (qValues != null) {
					System.arraycopy(qValues, 0, next, 0, Math.min(qValues.length, actionLen));
				}
				qValues = next;
			}
			if (actionCounts == null || actionCounts.length != actionLen) {
				int[] next = new int[actionLen];
				if (actionCounts != null) {
					System.arraycopy(actionCounts, 0, next, 0, Math.min(actionCounts.length, actionLen));
				}
				actionCounts = next;
			}
		}
	}
}
