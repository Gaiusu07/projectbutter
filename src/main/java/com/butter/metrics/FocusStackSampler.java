package com.butter.metrics;

import com.butter.core.ButterClientMod;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Samples the render thread only while it is inside a marked piece of work (the local player's
 * tick, its render-state extraction), so a cost that is spread thin over every frame can be
 * split by mod and method. Stacks are taken a few times per second at most, so it costs far less
 * than the work it measures. Results are logged on world exit.
 */
public final class FocusStackSampler {
	public static final int NONE = 0;
	public static final int PLAYER_TICK = 1;
	public static final int PLAYER_EXTRACT = 2;
	/** The client tick ({@code Minecraft.tick}) outside the local player's own tick. */
	public static final int CLIENT_TICK = 3;
	/** The integrated server's tick (single player), sampled on the server thread. */
	public static final int SERVER_TICK = 4;
	private static final int KINDS = 5;
	private static final String[] KIND_NAMES = {"", "player tick", "player extraction", "client tick (player excluded)", "integrated server tick"};
	/** Method that must be on the stack for a sample of each kind to count (filters late samples). */
	private static final String[] KIND_ANCHORS = {"", "tickNonPassenger", "extractEntity", "tick", "tickServer"};
	private static final long INTERVAL_NANOS = 2_000_000L;
	private static final int TOP = 12;

	private static final FocusStackSampler INSTANCE = new FocusStackSampler();

	private volatile int focus = NONE;
	private volatile boolean enabled;
	private volatile Thread target;
	private Thread worker;
	@SuppressWarnings("unchecked")
	private final Map<String, Integer>[] byMod = new Map[] {new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>()};
	@SuppressWarnings("unchecked")
	private final Map<String, Integer>[] byMethod = new Map[] {new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>()};
	/** Client tick only: the part of {@code Minecraft.tick} each sample is in (its first two calls down). */
	private final Map<String, Integer> byPhase = new HashMap<>();
	private final int[] samples = new int[KINDS];
	/** Server tick only: the part of the tick each sample is in (its first three calls down). */
	private final Map<String, Integer> byServerPhase = new HashMap<>();
	/** Server tick only: the innermost five game or mod frames of each sample (who calls the hot methods). */
	private final Map<String, Integer> serverChains = new HashMap<>();
	private volatile boolean serverInTick;
	private volatile Thread serverThread;
	private long serverPolls;
	private long serverBusy;
	private long serverTicks;
	private long serverTickNanos;
	private long serverTickStart;
	/** Server entity ticks by type (with passengers): nanoseconds and count, while sampling. */
	private final Map<net.minecraft.world.entity.EntityType<?>, long[]> serverEntityTicks = new HashMap<>();

	private FocusStackSampler() {
	}

	public static FocusStackSampler getInstance() {
		return INSTANCE;
	}

	/** Render thread, each frame: follows the hitch-watch switch. */
	public void setEnabled(boolean wanted) {
		enabled = wanted;
		if (!wanted || worker != null) {
			return;
		}
		target = Thread.currentThread();
		worker = new Thread(this::run, "butter-focus-sampler");
		worker.setDaemon(true);
		worker.start();
	}

	/** Render thread: marks the start of a piece of work; returns the previous mark to restore. */
	public int enter(int kind) {
		int prev = focus;
		if (enabled) {
			focus = kind;
		}
		return prev;
	}

	public void exit(int previous) {
		focus = previous;
	}

	/** Server thread, start of {@code MinecraftServer.tickServer}. */
	public void serverTickStart() {
		if (!enabled) {
			return;
		}
		serverThread = Thread.currentThread();
		serverTickStart = System.nanoTime();
		serverInTick = true;
	}

	/** Server thread: whether entity ticks should be timed (sampling is on and a tick is running). */
	public boolean timingServerEntities() {
		return serverInTick;
	}

	/** Server thread: one entity tick of the given type took {@code nanos}. */
	public synchronized void serverEntityTick(net.minecraft.world.entity.EntityType<?> type, long nanos) {
		long[] v = serverEntityTicks.computeIfAbsent(type, t -> new long[2]);
		v[0] += nanos;
		v[1]++;
	}

	/** Server thread, end of the tick. */
	public void serverTickEnd() {
		if (!serverInTick) {
			return;
		}
		serverInTick = false;
		synchronized (this) {
			serverTicks++;
			serverTickNanos += System.nanoTime() - serverTickStart;
		}
	}

	private void run() {
		long next = System.nanoTime();
		while (true) {
			try {
				next += INTERVAL_NANOS;
				long sleep = next - System.nanoTime();
				if (sleep > 0) {
					Thread.sleep(sleep / 1_000_000L, (int) (sleep % 1_000_000L));
				} else {
					next = System.nanoTime();
				}
				Thread st = serverThread;
				if (enabled && st != null && st.isAlive()) {
					boolean busy = serverInTick;
					synchronized (this) {
						serverPolls++;
						if (busy) {
							serverBusy++;
						}
					}
					if (busy) {
						record(SERVER_TICK, st.getStackTrace());
					}
				}
				int kind = focus;
				Thread t = target;
				if (kind == NONE || t == null || !enabled) {
					continue;
				}
				record(kind, t.getStackTrace());
			} catch (InterruptedException e) {
				return;
			} catch (Throwable ignored) {
				// Sampling must never disturb the game.
			}
		}
	}

	private void record(int kind, StackTraceElement[] st) {
		int anchorAt = -1;
		for (int i = 0; i < st.length; i++) {
			if (isAnchor(kind, st[i])) {
				anchorAt = i;
				break;
			}
		}
		if (anchorAt < 0) {
			return;
		}
		String phase = null;
		if (kind == CLIENT_TICK || kind == SERVER_TICK) {
			int taken = 0;
			int depth = kind == SERVER_TICK ? 3 : 2;
			for (int i = anchorAt - 1; i >= 0 && taken < depth; i--) {
				if (isLibrary(st[i].getClassName()) || st[i].getMethodName().contains("mixinextras$bridge")) {
					continue;
				}
				phase = phase == null ? shortName(st[i]) : phase + " > " + shortName(st[i]);
				taken++;
			}
		}
		String mod = "minecraft";
		String method = null;
		for (StackTraceElement e : st) {
			String c = e.getClassName();
			if (method == null && !isLibrary(c)) {
				method = shortName(e);
			}
			if (isPassThrough(st, e)) {
				continue;
			}
			String owner = modOf(e);
			if (owner != null) {
				mod = owner;
				break;
			}
			if (isAnchor(kind, e)) {
				break;
			}
		}
		synchronized (this) {
			samples[kind]++;
			if (phase != null) {
				(kind == SERVER_TICK ? byServerPhase : byPhase).merge(phase, 1, Integer::sum);
			}
			byMod[kind].merge(mod, 1, Integer::sum);
			if (kind == SERVER_TICK) {
				serverChains.merge(chain(st), 1, Integer::sum);
			}
			if (method != null) {
				byMethod[kind].merge(method, 1, Integer::sum);
			}
		}
	}

	/**
	 * A wrapper handler (wrapOperation, wrapMethod) whose next inner frame is the wrapped call itself: the
	 * time below it is the wrapped code, not the wrapper, so it is not charged to the wrapping mod.
	 */
	private static boolean isPassThrough(StackTraceElement[] st, StackTraceElement e) {
		String m = e.getMethodName();
		if (!m.startsWith("wrapOperation$") && !m.startsWith("wrapMethod$") && !m.startsWith("wrapWithCondition$")) {
			return false;
		}
		int i = -1;
		for (int k = 0; k < st.length; k++) {
			if (st[k] == e) {
				i = k;
				break;
			}
		}
		for (int k = i - 1; k >= 0; k--) {
			String c = st[k].getClassName();
			String im = st[k].getMethodName();
			if (c.startsWith("com.llamalad7.") || im.contains("mixinextras$bridge")) {
				continue;
			}
			return im.contains("$wrapped$") || im.contains("original") || !im.contains("$");
		}
		return false;
	}

	private static String chain(StackTraceElement[] st) {
		StringBuilder sb = new StringBuilder();
		int taken = 0;
		for (int i = 0; i < st.length && taken < 5; i++) {
			StackTraceElement e = st[i];
			if (isLibrary(e.getClassName()) || e.getMethodName().contains("mixinextras$bridge")) {
				continue;
			}
			if (sb.length() > 0) {
				sb.append(" < ");
			}
			sb.append(shortName(e)).append(':').append(e.getLineNumber());
			taken++;
		}
		return sb.toString();
	}

	private static boolean isAnchor(int kind, StackTraceElement e) {
		if (kind == CLIENT_TICK) {
			// The innermost frame of Minecraft.tick: its body may sit in a renamed method under mixin wrappers.
			String m = e.getMethodName();
			return (m.equals("tick") || m.startsWith("tick$")) && "net.minecraft.client.Minecraft".equals(e.getClassName());
		}
		return e.getMethodName().contains(KIND_ANCHORS[kind]);
	}

	/** Mod owning a frame: a mixin handler merged into a game class, or a class outside the game and libraries. */
	private static String modOf(StackTraceElement e) {
		String m = e.getMethodName();
		int d = m.indexOf('$');
		if (d > 0) {
			String[] parts = m.split("\\$");
			// handler$abc000$modid$method, wrapOperation$abc000$modid$method, ...
			if (parts.length >= 4 && parts[1].length() == 6 && parts[1].endsWith("000")) {
				// Butter's own timing and sampling wrappers only measure what runs inside them.
				if (parts[2].equals("butter") && (parts[3].startsWith("time") || parts[3].startsWith("focus") || parts[3].startsWith("profile"))) {
					return null;
				}
				return parts[2];
			}
		}
		String c = e.getClassName();
		if (isLibrary(c) || c.startsWith("net.minecraft.") || c.startsWith("com.mojang.")) {
			return null;
		}
		if (c.startsWith("com.butter.metrics.")) {
			return null;
		}
		String[] p = c.split("\\.");
		return p.length >= 3 ? p[0] + "." + p[1] : c;
	}

	private static boolean isLibrary(String c) {
		return c.startsWith("java.") || c.startsWith("jdk.") || c.startsWith("sun.") || c.startsWith("it.unimi.")
			|| c.startsWith("org.lwjgl.") || c.startsWith("com.google.") || c.startsWith("org.joml.")
			|| c.startsWith("org.spongepowered.") || c.startsWith("com.llamalad7.") || c.startsWith("kotlin.");
	}

	private static String shortName(StackTraceElement e) {
		String c = e.getClassName();
		int dot = c.lastIndexOf('.');
		return (dot >= 0 ? c.substring(dot + 1) : c) + "." + e.getMethodName();
	}

	/** Logs and clears what was gathered (world exit). */
	public void logAndReset() {
		List<String> lines = new ArrayList<>();
		synchronized (this) {
			for (int k = 1; k < samples.length; k++) {
				if (samples[k] == 0) {
					continue;
				}
				lines.add(String.format(Locale.ROOT, "[Butter] Where the %s goes (%d samples):", KIND_NAMES[k], samples[k]));
				lines.add("[Butter]   by mod: " + top(byMod[k], samples[k]));
				lines.add("[Butter]   by method: " + top(byMethod[k], samples[k]));
				if (k == CLIENT_TICK) {
					lines.add("[Butter]   by part: " + top(byPhase, samples[k]));
					byPhase.clear();
				}
				if (k == SERVER_TICK) {
					lines.add(String.format(Locale.ROOT, "[Butter]   server thread busy ticking %.0f%% of the time, %.1f ms per tick over %d ticks",
						serverPolls > 0 ? 100.0 * serverBusy / serverPolls : 0.0, serverTicks > 0 ? serverTickNanos / 1e6 / serverTicks : 0.0, serverTicks));
					lines.add("[Butter]   by part: " + top(byServerPhase, samples[k]));
					byServerPhase.clear();
					final int total = samples[k];
					serverChains.entrySet().stream()
						.sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
						.limit(20)
						.forEach(en -> lines.add(String.format(Locale.ROOT, "[Butter]   hot path %.1f%%: %s", 100.0 * en.getValue() / total, en.getKey())));
					serverChains.clear();
					if (!serverEntityTicks.isEmpty() && serverTicks > 0) {
						final long ticks = serverTicks;
						StringBuilder sb = new StringBuilder();
						serverEntityTicks.entrySet().stream()
							.sorted((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]))
							.limit(TOP)
							.forEach(en -> sb.append(sb.length() > 0 ? ", " : "")
								.append(net.minecraft.world.entity.EntityType.getKey(en.getKey()))
								.append(String.format(Locale.ROOT, " %.2f ms/tick (%.0f)", en.getValue()[0] / 1e6 / ticks, (double) en.getValue()[1] / ticks)));
						lines.add("[Butter]   entity ticks by type (ms per server tick, entities ticked per tick): " + sb);
						serverEntityTicks.clear();
					}
					serverPolls = 0;
					serverBusy = 0;
					serverTicks = 0;
					serverTickNanos = 0;
				}
				samples[k] = 0;
				byMod[k].clear();
				byMethod[k].clear();
			}
		}
		for (String l : lines) {
			ButterClientMod.LOGGER.info(l);
		}
	}

	private static String top(Map<String, Integer> counts, int total) {
		StringBuilder sb = new StringBuilder();
		counts.entrySet().stream()
			.sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
			.limit(TOP)
			.forEach(e -> sb.append(sb.length() > 0 ? ", " : "")
				.append(e.getKey()).append(' ')
				.append(String.format(Locale.ROOT, "%.0f%%", 100.0 * e.getValue() / total)));
		return sb.toString();
	}
}
