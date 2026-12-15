package com.butter.opt.entities;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * Many model mods build an entity type's model, textures and animations the first time it is
 * drawn, which costs one frame 10–30 ms each time a new kind of mob appears. This extracts every
 * entity type's render state once ahead of time, discarding the result: during the world loading
 * screen with a large per-frame budget; in game only types of entities already loaded are warmed.
 *
 * <p>Types of entities already in the world are warmed with the real entity; the rest of the
 * summonable types with a temporary instance that is never added to the world. Building a modded
 * entity can take tens of milliseconds, so temporary instances are only made on the loading screen.
 */
public final class EntityModelPrewarmer {
	private static final EntityModelPrewarmer INSTANCE = new EntityModelPrewarmer();
	private static final long LOADING_BUDGET_NANOS = 40_000_000L;
	private static final long INGAME_BUDGET_NANOS = 1_000_000L;
	private static final int LIVE_SCAN_INTERVAL_FRAMES = 30;
	private static final int MAX_LOGGED_FAILURES = 5;
	/** Ids for temporary entities: negative and far from any id the server hands out, so nothing can collide. */
	private int nextTempId = Integer.MIN_VALUE / 2;

	private final Set<EntityType<?>> done = Collections.newSetFromMap(new IdentityHashMap<>());
	private final ArrayDeque<EntityType<?>> registryQueue = new ArrayDeque<>();
	private boolean queueBuilt;
	private boolean summaryLogged;
	private int frameCounter;
	private int failures;
	private int loggedFailures;
	private int warmed;
	private long warmNanos;
	private long spentNanos;
	private long slowestNanos;
	private String slowestType = "-";

	private EntityModelPrewarmer() {
	}

	public static EntityModelPrewarmer getInstance() {
		return INSTANCE;
	}

	/** Called once per frame on the render thread. */
	public void onFrame(Minecraft mc) {
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled || !config.quality.prewarmEntityModels
			|| mc.level == null || mc.player == null || mc.levelRenderer == null) {
			return;
		}
		boolean loading = mc.gui != null && mc.gui.screen() instanceof LevelLoadingScreen;
		if (!loading && frameCounter++ % LIVE_SCAN_INTERVAL_FRAMES != 0) {
			return; // in game only look for new live types now and then
		}
		long frameStart = System.nanoTime();
		try {
			runFrame(mc, loading, frameStart + (loading ? LOADING_BUDGET_NANOS : INGAME_BUDGET_NANOS));
		} finally {
			spentNanos += System.nanoTime() - frameStart;
		}
	}

	private void runFrame(Minecraft mc, boolean loading, long deadline) {
		EntityRenderDispatcher dispatcher = mc.levelRenderer.entityRenderDispatcher();
		if (loading) {
			try {
				dispatcher.prepare(mc.gameRenderer.mainCamera(), mc.player);
			} catch (Throwable t) {
				return; // camera not ready yet; try next frame
			}
		}

		// 1) Types of entities already loaded: the most likely to appear next.
		for (Entity entity : mc.level.entitiesForRendering()) {
			if (System.nanoTime() > deadline) {
				return;
			}
			EntityType<?> type = entity.getType();
			if (type.getBaseClass() == net.minecraft.world.entity.player.Player.class || done.contains(type)) {
				continue;
			}
			warm(dispatcher, entity, type);
		}

		// 2) Every other summonable type, with a throwaway instance, only behind the loading screen.
		if (!loading) {
			if (queueBuilt && !summaryLogged) {
				logSummary(registryQueue.size());
				registryQueue.clear();
			}
			return;
		}
		if (!queueBuilt) {
			for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
				if (!net.minecraft.world.entity.player.Player.class.isAssignableFrom(type.getBaseClass()) && type.canSummon()) {
					registryQueue.add(type);
				}
			}
			queueBuilt = true;
		}
		while (!registryQueue.isEmpty() && System.nanoTime() <= deadline) {
			EntityType<?> type = registryQueue.poll();
			if (done.contains(type)) {
				continue;
			}
			Entity temp;
			try {
				temp = type.create(mc.level, EntitySpawnReason.LOAD);
			} catch (Throwable t) {
				done.add(type);
				noteFailure(type, "create", t);
				continue;
			}
			if (temp == null) {
				done.add(type);
				failures++;
				continue;
			}
			try {
				// Renderers read the id (animation offsets, per-entity caches); a temporary instance never got one.
				temp.setId(nextTempId++);
				temp.setPos(mc.player.getX(), mc.player.getY(), mc.player.getZ());
				warm(dispatcher, temp, type);
			} finally {
				try {
					temp.discard();
				} catch (Throwable ignored) {
					// never added to the level; nothing else to clean up
				}
			}
		}
		if (registryQueue.isEmpty() && !summaryLogged) {
			logSummary(0);
		}
	}

	private void logSummary(int notReached) {
		summaryLogged = true;
		ButterClientMod.LOGGER.info("[Butter] Entity models prewarmed: {} types in {} ms (slowest: {} at {} ms), {} failed, {} left for when they first appear.",
			warmed, String.format(java.util.Locale.ROOT, "%.0f", warmNanos / 1e6), slowestType,
			String.format(java.util.Locale.ROOT, "%.1f", slowestNanos / 1e6), failures, notReached);
	}

	private void noteFailure(EntityType<?> type, String step, Throwable t) {
		failures++;
		if (loggedFailures < MAX_LOGGED_FAILURES) {
			loggedFailures++;
			ButterClientMod.LOGGER.info("[Butter] Prewarm {} of {} failed: {}", step,
				BuiltInRegistries.ENTITY_TYPE.getKey(type), rootCause(t));
		}
	}

	private static String rootCause(Throwable t) {
		Throwable root = t;
		while (root.getCause() != null && root.getCause() != root) {
			root = root.getCause();
		}
		StackTraceElement[] st = root.getStackTrace();
		return root + (st.length > 0 ? " at " + st[0] : "");
	}

	private void warm(EntityRenderDispatcher dispatcher, Entity entity, EntityType<?> type) {
		done.add(type);
		long t0 = System.nanoTime();
		try {
			dispatcher.extractEntity(entity, 1.0f);
			warmed++;
		} catch (Throwable t) {
			noteFailure(type, "extract", t);
		} finally {
			long dt = System.nanoTime() - t0;
			warmNanos += dt;
			if (dt > slowestNanos) {
				slowestNanos = dt;
				slowestType = String.valueOf(BuiltInRegistries.ENTITY_TYPE.getKey(type));
			}
		}
	}

	/** A resource reload drops the models mods built; warm again. */
	public void reset() {
		done.clear();
		registryQueue.clear();
		queueBuilt = false;
		summaryLogged = false;
		warmed = 0;
		failures = 0;
		loggedFailures = 0;
		warmNanos = 0;
		slowestNanos = 0;
		slowestType = "-";
	}

	public int getWarmedCount() {
		return warmed;
	}

	public int getFailureCount() {
		return failures;
	}

	/** Total render-thread time this class has used, creation of temporary entities included. */
	public long getSpentNanos() {
		return spentNanos;
	}
}
