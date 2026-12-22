package com.butter.metrics;

import com.butter.core.ButterClientMod;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedClass;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * JFR allocation sampling during a benchmark ({@code jdk.ObjectAllocationSample}, throttled, so
 * its cost is small), parsed afterwards on a background thread into bytes per mod, per code
 * location and per allocated type. Each sample's weight approximates the bytes allocated since
 * the previous sample on that thread, so the totals are estimates of the real amounts.
 *
 * <p>A sample belongs to the mod nearest the allocation on its stack: a frame of a mod's own
 * classes, or a method a mixin merged into a vanilla class (Fabric's Mixin names those
 * {@code handler$abc000$modid$name}, and {@code @Unique} members usually carry a
 * {@code modid$} prefix). Stacks with no mod frame are Minecraft's own.
 */
final class AllocationSampler {
	private static final Pattern MIXIN_MERGED = Pattern.compile("\\$[a-z]{3}\\d{3}\\$([a-z0-9_.\\-]+)\\$");
	private static final int TOP_MODS = 15;
	private static final int TOP_SITES = 25;
	private static final int TOP_TYPES = 12;
	private static volatile String unavailable;

	private final Recording recording;
	private final Path file;

	private AllocationSampler(Recording recording, Path file) {
		this.recording = recording;
		this.file = file;
	}

	static String unavailableReason() {
		return unavailable;
	}

	static AllocationSampler tryStart() {
		try {
			Path file = Files.createTempFile("butter-alloc-", ".jfr");
			Recording recording = new Recording();
			recording.setName("Butter allocation sampling");
			recording.enable("jdk.ObjectAllocationSample").with("throttle", "400/s").withStackTrace();
			recording.enable("jdk.GarbageCollection");
			recording.setToDisk(true);
			recording.start();
			unavailable = null;
			return new AllocationSampler(recording, file);
		} catch (Throwable t) {
			unavailable = t.getClass().getSimpleName() + (t.getMessage() != null ? ": " + t.getMessage() : "");
			ButterClientMod.LOGGER.info("[Butter] JFR allocation sampling unavailable ({}).", unavailable);
			return null;
		}
	}

	void finishAsync(String baseName, double seconds) {
		try {
			recording.stop();
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Could not stop the allocation recording.", t);
			try {
				recording.close();
			} catch (Throwable ignored) {
			}
			closeQuietly();
			return;
		}
		CompletableFuture.runAsync(() -> {
			try {
				try {
					recording.dump(file);
				} finally {
					recording.close();
				}
				String text = analyze(seconds);
				ButterClientMod.LOGGER.info("\n{}", text);
				Path dir = FabricLoader.getInstance().getConfigDir().resolve("butter-benchmarks");
				Files.createDirectories(dir);
				Files.writeString(dir.resolve(baseName + "-allocations.txt"), text, StandardCharsets.UTF_8);
			} catch (Throwable t) {
				ButterClientMod.LOGGER.warn("[Butter] Allocation analysis failed.", t);
			} finally {
				closeQuietly();
			}
		});
	}

	private void closeQuietly() {
		try {
			Files.deleteIfExists(file);
		} catch (Throwable ignored) {
		}
	}

	// ---- Analysis ------------------------------------------------------------------------------

	private String analyze(double seconds) throws Exception {
		ModIndex mods = new ModIndex();
		Map<String, long[]> byMod = new HashMap<>();
		Map<String, Map<String, long[]>> sitesByMod = new HashMap<>();
		Map<String, Site> sites = new HashMap<>();
		Map<String, long[]> byType = new HashMap<>();
		Map<String, long[]> byThread = new HashMap<>();
		Map<String, long[]> gcByCause = new HashMap<>();
		long total = 0L;
		long samples = 0L;
		long gcCount = 0L;
		long gcPauseNanos = 0L;
		long gcMaxPauseNanos = 0L;

		try (RecordingFile in = new RecordingFile(file)) {
			while (in.hasMoreEvents()) {
				RecordedEvent event = in.readEvent();
				String name = event.getEventType().getName();
				if (name.equals("jdk.GarbageCollection")) {
					gcCount++;
					Duration pauses = event.getDuration("sumOfPauses");
					long p = pauses != null ? pauses.toNanos() : 0L;
					gcPauseNanos += p;
					gcMaxPauseNanos = Math.max(gcMaxPauseNanos, event.getDuration("longestPause") != null ? event.getDuration("longestPause").toNanos() : p);
					String key = event.getString("name") + " / " + event.getString("cause");
					long[] g = gcByCause.computeIfAbsent(key, k -> new long[2]);
					g[0]++;
					g[1] += p;
					continue;
				}
				if (!name.equals("jdk.ObjectAllocationSample")) {
					continue;
				}
				long weight = event.getLong("weight");
				if (weight <= 0L) {
					continue;
				}
				samples++;
				total += weight;
				RecordedClass type = event.getClass("objectClass");
				add(byType, type != null ? prettyType(type.getName()) : "?", weight);
				RecordedThread thread = event.getThread();
				add(byThread, AllocationProfiler.groupName(thread != null ? thread.getJavaName() : null), weight);

				RecordedStackTrace stack = event.getStackTrace();
				List<RecordedFrame> frames = stack != null ? stack.getFrames() : List.of();
				String mod = null;
				String site = null;
				boolean sawMinecraft = false;
				for (RecordedFrame frame : frames) {
					RecordedMethod method = frame.getMethod();
					if (method == null || method.getType() == null) {
						continue;
					}
					String cls = method.getType().getName();
					if (site == null && !isLibrary(cls)) {
						site = shortClass(cls) + "." + method.getName() + (frame.getLineNumber() > 0 ? ":" + frame.getLineNumber() : "");
					}
					String owner = mods.ownerOf(cls, method.getName());
					if (owner == null) {
						continue;
					}
					if (owner.equals(ModIndex.MINECRAFT)) {
						sawMinecraft = true;
						continue;
					}
					mod = owner;
					break;
				}
				if (mod == null) {
					mod = sawMinecraft ? "minecraft" : "java/libraries";
				}
				if (site == null) {
					site = frames.isEmpty() ? "(no stack)" : "(only JDK/libraries)";
				}
				add(byMod, mod, weight);
				add(sitesByMod.computeIfAbsent(mod, k -> new HashMap<>()), site, weight);
				Site s = sites.computeIfAbsent(site + "\u0000" + mod, k -> new Site());
				s.bytes += weight;
				if (type != null) {
					s.types.merge(prettyType(type.getName()), weight, Long::sum);
				}
			}
		}

		StringBuilder sb = new StringBuilder();
		sb.append("==================== Butter: allocations (JFR sampling) ====================\n");
		sb.append(String.format(Locale.ROOT,
			"Estimated total: %.1f MB in %.1f s (%.0f MB/s) | %d samples | GCs: %d, pauses %.1f ms in total, longest %.1f ms%n",
			total / 1048576.0, seconds, total / seconds / 1048576.0, samples, gcCount, gcPauseNanos / 1e6, gcMaxPauseNanos / 1e6));
		sb.append("The values are proportional estimates (each sample stands for what the thread allocated since the one before).\n");

		sb.append("\n--- Per mod (the one closest to the allocation on the stack) ---\n");
		for (Map.Entry<String, long[]> e : top(byMod, TOP_MODS)) {
			long b = e.getValue()[0];
			sb.append(String.format(Locale.ROOT, "%-28s %8.1f MB/s  %5.1f%%   main places: %s%n",
				e.getKey(), b / seconds / 1048576.0, pct(b, total), topSites(sitesByMod.get(e.getKey()), b)));
		}

		sb.append("\n--- Per code location (first method outside the JDK) ---\n");
		List<Map.Entry<String, Site>> siteList = new ArrayList<>(sites.entrySet());
		siteList.sort((a, b) -> Long.compare(b.getValue().bytes, a.getValue().bytes));
		for (int i = 0; i < Math.min(TOP_SITES, siteList.size()); i++) {
			Map.Entry<String, Site> e = siteList.get(i);
			String[] key = e.getKey().split("\u0000", 2);
			Site s = e.getValue();
			sb.append(String.format(Locale.ROOT, "%6.1f MB/s %5.1f%%  %s  [%s]  types: %s%n",
				s.bytes / seconds / 1048576.0, pct(s.bytes, total), key[0], key[1], topTypes(s.types, s.bytes)));
		}

		sb.append("\n--- Per allocated type ---\n");
		for (Map.Entry<String, long[]> e : top(byType, TOP_TYPES)) {
			sb.append(String.format(Locale.ROOT, "%6.1f MB/s %5.1f%%  %s%n",
				e.getValue()[0] / seconds / 1048576.0, pct(e.getValue()[0], total), e.getKey()));
		}

		sb.append("\n--- Per thread ---\n");
		for (Map.Entry<String, long[]> e : top(byThread, 10)) {
			sb.append(String.format(Locale.ROOT, "%6.1f MB/s %5.1f%%  %s%n",
				e.getValue()[0] / seconds / 1048576.0, pct(e.getValue()[0], total), e.getKey()));
		}

		if (!gcByCause.isEmpty()) {
			sb.append("\n--- Garbage collections (collector / cause) ---\n");
			List<Map.Entry<String, long[]>> gcs = new ArrayList<>(gcByCause.entrySet());
			gcs.sort((a, b) -> Long.compare(b.getValue()[1], a.getValue()[1]));
			for (Map.Entry<String, long[]> e : gcs) {
				sb.append(String.format(Locale.ROOT, "%4d×  %7.1f ms paused  %s%n", e.getValue()[0], e.getValue()[1] / 1e6, e.getKey()));
			}
		}
		sb.append("=====================================================================================\n");
		return sb.toString();
	}

	private static void add(Map<String, long[]> map, String key, long weight) {
		map.computeIfAbsent(key, k -> new long[1])[0] += weight;
	}

	private static List<Map.Entry<String, long[]>> top(Map<String, long[]> map, int n) {
		List<Map.Entry<String, long[]>> list = new ArrayList<>(map.entrySet());
		list.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
		return list.subList(0, Math.min(n, list.size()));
	}

	private static String topSites(Map<String, long[]> sites, long modTotal) {
		if (sites == null) {
			return "";
		}
		StringBuilder sb = new StringBuilder();
		for (Map.Entry<String, long[]> e : top(sites, 3)) {
			if (sb.length() > 0) {
				sb.append(", ");
			}
			sb.append(e.getKey()).append(String.format(Locale.ROOT, " (%.0f%%)", pct(e.getValue()[0], modTotal)));
		}
		return sb.toString();
	}

	private static String topTypes(Map<String, Long> types, long siteTotal) {
		List<Map.Entry<String, Long>> list = new ArrayList<>(types.entrySet());
		list.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < Math.min(3, list.size()); i++) {
			if (i > 0) {
				sb.append(", ");
			}
			sb.append(list.get(i).getKey()).append(String.format(Locale.ROOT, " %.0f%%", pct(list.get(i).getValue(), siteTotal)));
		}
		return sb.toString();
	}

	private static double pct(long part, long whole) {
		return whole > 0 ? 100.0 * part / whole : 0.0;
	}

	private static boolean isLibrary(String cls) {
		return cls.startsWith("java.") || cls.startsWith("jdk.") || cls.startsWith("sun.") || cls.startsWith("com.sun.")
			|| cls.startsWith("it.unimi.dsi.") || cls.startsWith("com.google.") || cls.startsWith("org.joml.")
			|| cls.startsWith("kotlin.") || cls.startsWith("org.slf4j.") || cls.startsWith("org.apache.logging.")
			|| cls.startsWith("com.llamalad7.") || cls.startsWith("org.spongepowered.");
	}

	private static String shortClass(String cls) {
		int dot = cls.lastIndexOf('.');
		if (dot < 0) {
			return cls;
		}
		// Keep the last package segment for context: "chunk.SectionCompiler".
		int prev = cls.lastIndexOf('.', dot - 1);
		return cls.substring(prev + 1);
	}

	private static String prettyType(String jfrName) {
		// JFR array names look like "[I" or "[Lnet.minecraft.Foo;".
		if (!jfrName.startsWith("[")) {
			return shortClass(jfrName);
		}
		int dims = 0;
		while (dims < jfrName.length() && jfrName.charAt(dims) == '[') {
			dims++;
		}
		String rest = jfrName.substring(dims);
		String base = switch (rest.charAt(0)) {
			case 'B' -> "byte";
			case 'C' -> "char";
			case 'S' -> "short";
			case 'I' -> "int";
			case 'J' -> "long";
			case 'F' -> "float";
			case 'D' -> "double";
			case 'Z' -> "boolean";
			case 'L' -> shortClass(rest.substring(1, rest.length() - (rest.endsWith(";") ? 1 : 0)));
			default -> rest;
		};
		return base + "[]".repeat(dims);
	}

	private static final class Site {
		long bytes;
		final Map<String, Long> types = new HashMap<>();
	}

	/** Which mod a stack frame belongs to: by merged-mixin method name, else by the class's jar. */
	private static final class ModIndex {
		static final String MINECRAFT = "\u0000minecraft";
		private final Map<String, String> byPackage = new HashMap<>();
		private final List<ModContainer> candidates = new ArrayList<>();
		private final Set<String> modIds = new HashSet<>();

		ModIndex() {
			for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
				String id = mod.getMetadata().getId();
				modIds.add(id);
				if (id.equals("java") || id.equals("minecraft") || id.equals("fabricloader") || id.equals("mixinextras")) {
					continue;
				}
				candidates.add(mod);
			}
		}

		/** Mod id, {@link #MINECRAFT}, or null for JDK and library frames. */
		String ownerOf(String cls, String method) {
			Matcher m = MIXIN_MERGED.matcher(method);
			if (m.find()) {
				return display(m.group(1));
			}
			int dollar = method.indexOf('$');
			if (dollar > 0) {
				String prefix = method.substring(0, dollar);
				if (!prefix.equals("lambda") && !prefix.equals("access") && modIds.contains(prefix)) {
					return display(prefix);
				}
			}
			if (isLibrary(cls) || cls.startsWith("net.fabricmc.loader.")) {
				return null;
			}
			if (cls.startsWith("net.minecraft.") || cls.startsWith("com.mojang.")) {
				return MINECRAFT;
			}
			if (cls.startsWith("net.fabricmc.fabric.")) {
				return "fabric-api";
			}
			int dot = cls.lastIndexOf('.');
			String pkg = dot > 0 ? cls.substring(0, dot) : "";
			String owner = byPackage.get(pkg);
			if (owner == null) {
				owner = findOwner(cls, pkg);
				byPackage.put(pkg, owner);
			}
			return owner.isEmpty() ? null : owner;
		}

		private String findOwner(String cls, String pkg) {
			String entry = cls.replace('.', '/') + ".class";
			// Mods whose id appears in the package are checked first: usually the right one.
			List<ModContainer> ordered = new ArrayList<>(candidates.size());
			for (ModContainer mod : candidates) {
				String id = mod.getMetadata().getId().replace("-", "").replace("_", "");
				if (!id.isEmpty() && pkg.replace("_", "").contains(id)) {
					ordered.add(0, mod);
				} else {
					ordered.add(mod);
				}
			}
			for (ModContainer mod : ordered) {
				try {
					for (Path root : mod.getRootPaths()) {
						if (Files.exists(root.resolve(entry))) {
							return display(mod.getMetadata().getId());
						}
					}
				} catch (Throwable ignored) {
				}
			}
			return "";
		}

		private static String display(String id) {
			return id.startsWith("fabric-") || id.equals("fabric-api") ? "fabric-api" : id;
		}
	}
}
