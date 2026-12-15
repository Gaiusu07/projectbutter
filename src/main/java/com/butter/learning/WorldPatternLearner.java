package com.butter.learning;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.config.LearningAggressiveness;
import com.butter.core.ButterClientMod;
import com.butter.metrics.ButterDiagnostics;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lightweight contextual reinforcement learner (pure Java, < 0.05ms per evaluation window).
 * <p>
 * Evaluates discrete optimization actions over 1.5-second windows using frametime reduction
 * and 1% low improvements as reward, while penalizing frametime spikes. Learned Q-values
 * are persisted per world/dimension in {@link WorldMemoryStorage}.
 */
public final class WorldPatternLearner {
	private static final long EVALUATION_WINDOW_NANOS = 1_500_000_000L;
	private static final int MAX_FRAME_SAMPLES = 512;
	private static final int MIN_FRAMES_FOR_UPDATE = 12;
	private static final double ACTION_SWITCH_HYSTERESIS = 0.08;
	private static final int SWITCH_COOLDOWN_WINDOWS = 2;
	private static final int ROLLBACK_COOLDOWN_WINDOWS = 3;
	private static final int BASELINE_RECHECK_WINDOWS = 20;
	private static final WorldPatternLearner INSTANCE = new WorldPatternLearner();

	private final Object stateLock = new Object();
	private final ExecutorService memorySaveExecutor = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "butter-memory-io");
		t.setDaemon(true);
		return t;
	});
	private final long[] windowFramesNanos = new long[MAX_FRAME_SAMPLES];
	private final long[] scratchSortedNanos = new long[MAX_FRAME_SAMPLES];
	private int windowFrameCount = 0;
	private int windowWriteIndex = 0;
	private long windowStartNanos = System.nanoTime();

	private final AtomicInteger visibleBlockEntityCounter = new AtomicInteger(0);
	private final AtomicInteger particleSpawnCounter = new AtomicInteger(0);

	private boolean prevCamValid = false;
	private double prevCamX = 0.0;
	private double prevCamY = 0.0;
	private double prevCamZ = 0.0;

	private volatile LearnedRuntimeAdjustments activeAdjustments = LearnedRuntimeAdjustments.NEUTRAL;
	private volatile WorldSceneSignature currentSignature;
	private volatile LearningAction currentAction = LearningAction.BASELINE;
	private volatile double lastReward = 0.0;
	private volatile double lastEvalCostMs = 0.0;
	private volatile long totalEvaluations = 0L;
	private volatile long rollbackCount = 0L;

	private ButterDiagnostics.Snapshot lastWindowDiagnostics = null;
	private LearningAction previousSafeAction = LearningAction.BASELINE;
	private double prevWindowAvgMs = 0.0;
	private double prevWindowOnePercentLowMs = 0.0;
	private int actionCooldownWindows = 0;
	/** Windows still to discard after an action switch while its rebuild cost passes. */
	private int settleWindows = 0;
	private int windowsSinceBaseline = 0;

	private String currentWorldKey = "local_session";
	private String currentDimensionId = "minecraft:overworld";
	private WorldMemoryStorage.WorldMemoryData memoryData;
	private boolean memoryDirty = false;
	private int evaluationsSinceSave = 0;
	private long loadGeneration = 0L;
	private boolean asyncLoadInFlight = false;

	private WorldPatternLearner() {
	}

	public static WorldPatternLearner getInstance() {
		return INSTANCE;
	}

	public LearnedRuntimeAdjustments getActiveAdjustments() {
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled || config.general.lowOverheadMode || !config.learning.adaptiveLearningEnabled) {
			return LearnedRuntimeAdjustments.NEUTRAL;
		}
		return activeAdjustments;
	}

	/**
	 * Records a single frame duration in nanos into the fixed primitive ring buffer.
	 */
	public void recordFrameNanos(long durationNanos) {
		if (durationNanos <= 0L) {
			return;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled || config.general.lowOverheadMode || !config.learning.adaptiveLearningEnabled) {
			return;
		}
		synchronized (stateLock) {
			windowFramesNanos[windowWriteIndex] = durationNanos;
			windowWriteIndex = (windowWriteIndex + 1) % MAX_FRAME_SAMPLES;
			if (windowFrameCount < MAX_FRAME_SAMPLES) {
				windowFrameCount++;
			}
		}
	}

	public void recordVisibleBlockEntity() {
		ButterConfig config = ButterConfigManager.get();
		if (config.general.modEnabled && !config.general.lowOverheadMode && config.learning.adaptiveLearningEnabled) {
			visibleBlockEntityCounter.incrementAndGet();
		}
	}

	public void recordParticleSpawn() {
		ButterConfig config = ButterConfigManager.get();
		if (config.general.modEnabled && !config.general.lowOverheadMode && config.learning.adaptiveLearningEnabled) {
			particleSpawnCounter.incrementAndGet();
		}
	}

	/**
	 * Loads persisted world/dimension memory asynchronously when entering a world or changing dimensions
	 * so disk I/O never stalls the render thread.
	 */
	public void onWorldOrDimensionLoaded(Minecraft client, ClientLevel level) {
		if (level == null) {
			onWorldUnloading();
			return;
		}
		String nextWorldKey = WorldMemoryStorage.resolveWorldKey(client);
		String nextDimId = (level.dimension() != null && level.dimension().identifier() != null)
			? level.dimension().identifier().toString()
			: "minecraft:overworld";

		synchronized (stateLock) {
			saveIfDirtyLocked(false);
			this.currentWorldKey = nextWorldKey;
			this.currentDimensionId = nextDimId;
			this.memoryData = new WorldMemoryStorage.WorldMemoryData(nextWorldKey, nextDimId);
			this.memoryDirty = false;
			this.evaluationsSinceSave = 0;
			this.prevCamValid = false;
			this.currentAction = LearningAction.BASELINE;
			this.previousSafeAction = LearningAction.BASELINE;
			this.prevWindowAvgMs = 0.0;
			this.prevWindowOnePercentLowMs = 0.0;
			this.actionCooldownWindows = 0;
			this.activeAdjustments = LearnedRuntimeAdjustments.NEUTRAL;
			resetWindowLocked();

			WorldSceneSignature sig = WorldSceneSignature.capture(client, 0.0, 0.0, 0.0);
			this.currentSignature = sig;
			scheduleAsyncMemoryLoadLocked(nextWorldKey, nextDimId);
		}
	}

	public void onWorldUnloading() {
		synchronized (stateLock) {
			this.loadGeneration++;
			this.asyncLoadInFlight = false;
			saveIfDirtyLocked(false);
			this.memoryData = null;
			this.activeAdjustments = LearnedRuntimeAdjustments.NEUTRAL;
			this.currentAction = LearningAction.BASELINE;
			this.previousSafeAction = LearningAction.BASELINE;
			this.prevWindowAvgMs = 0.0;
			this.prevWindowOnePercentLowMs = 0.0;
			this.actionCooldownWindows = 0;
			this.currentSignature = null;
			this.prevCamValid = false;
			resetWindowLocked();
		}
	}

	public void onClientStopping() {
		Future<?> pendingFlush;
		synchronized (stateLock) {
			this.loadGeneration++;
			this.asyncLoadInFlight = false;
			pendingFlush = saveIfDirtyLocked(true);
			this.memoryData = null;
			this.activeAdjustments = LearnedRuntimeAdjustments.NEUTRAL;
			this.currentAction = LearningAction.BASELINE;
			this.previousSafeAction = LearningAction.BASELINE;
			this.prevWindowAvgMs = 0.0;
			this.prevWindowOnePercentLowMs = 0.0;
			this.actionCooldownWindows = 0;
			this.currentSignature = null;
			this.prevCamValid = false;
			resetWindowLocked();
		}
		awaitPendingFlush(pendingFlush);
	}

	/**
	 * Evaluates the current 1.5-second window and selects the next action on client ticks.
	 */
	public void onClientTick(Minecraft client) {
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled || config.general.lowOverheadMode || !config.learning.adaptiveLearningEnabled) {
			activeAdjustments = LearnedRuntimeAdjustments.NEUTRAL;
			return;
		}
		if (client == null || client.level == null || client.player == null || client.isPaused()) {
			return;
		}

		long now = System.nanoTime();
		long elapsedNanos = now - windowStartNanos;
		if (elapsedNanos < EVALUATION_WINDOW_NANOS) {
			return;
		}

		long evalStartNanos = System.nanoTime();
		try {
			double elapsedSeconds = Math.max(0.1, elapsedNanos / 1_000_000_000.0);
			double camSpeedBlocksPerSec = computeCameraSpeedBlocksPerSec(client, elapsedSeconds);
			int beCount = visibleBlockEntityCounter.getAndSet(0);
			int particleCount = particleSpawnCounter.getAndSet(0);

			synchronized (stateLock) {
				if (memoryData == null) {
					currentWorldKey = WorldMemoryStorage.resolveWorldKey(client);
					currentDimensionId = (client.level.dimension() != null && client.level.dimension().identifier() != null)
						? client.level.dimension().identifier().toString()
						: "minecraft:overworld";
					memoryData = new WorldMemoryStorage.WorldMemoryData(currentWorldKey, currentDimensionId);
					if (!asyncLoadInFlight) {
						scheduleAsyncMemoryLoadLocked(currentWorldKey, currentDimensionId);
					}
				}

				int n = Math.min(windowFrameCount, MAX_FRAME_SAMPLES);
				if (n < MIN_FRAMES_FOR_UPDATE) {
					resetWindowLocked();
					return;
				}

				double sumMs = 0.0;
				long worstNanos = 0L;
				for (int i = 0; i < n; i++) {
					long fn = windowFramesNanos[i];
					scratchSortedNanos[i] = fn;
					sumMs += fn / 1_000_000.0;
					if (fn > worstNanos) {
						worstNanos = fn;
					}
				}
				Arrays.sort(scratchSortedNanos, 0, n);
				int onePercentCount = Math.max(1, (int) Math.ceil(n * 0.01));
				double onePercentSumMs = 0.0;
				for (int i = n - onePercentCount; i < n; i++) {
					onePercentSumMs += scratchSortedNanos[i] / 1_000_000.0;
				}

				double avgFrameMs = sumMs / n;
				double onePercentLowMs = onePercentSumMs / onePercentCount;
				double worstSpikeMs = worstNanos / 1_000_000.0;
				// Hitches measured against this window's own median, so a heavy scene is not a hitch.
				long medianNanos = scratchSortedNanos[n >>> 1];
				long hitchNanos = Math.max(medianNanos * 5 / 2, medianNanos + 8_000_000L);
				int hitches = 0;
				for (int i = n - 1; i >= 0 && scratchSortedNanos[i] > hitchNanos; i--) {
					hitches++;
				}

				double bePerFrame = beCount / (double) n;
				double particlesPerSec = particleCount / elapsedSeconds;

				ButterDiagnostics.Snapshot nowDiag = ButterDiagnostics.getInstance().captureSnapshot();
				ButterDiagnostics.Delta diagDelta = lastWindowDiagnostics != null
					? nowDiag.deltaSince(lastWindowDiagnostics)
					: ButterDiagnostics.Delta.EMPTY;
				lastWindowDiagnostics = nowDiag;

				LearningAggressiveness aggr = config.learning.aggressiveness != null
					? config.learning.aggressiveness
					: LearningAggressiveness.MEDIUM;

				WorldSceneSignature windowSignature = WorldSceneSignature.capture(
					client, bePerFrame, particlesPerSec, camSpeedBlocksPerSec
				);
				// The window right after a switch pays for the switch (sections rebuilt at the new
				// distances), and a window whose scene changed measures the scene, not the action.
				boolean settling = settleWindows > 0;
				if (settling) {
					settleWindows--;
				}
				boolean sameScene = currentSignature != null
					&& currentSignature.toStorageKey().equals(windowSignature.toStorageKey());
				if (settling || !sameScene) {
					prevWindowAvgMs = avgFrameMs;
					prevWindowOnePercentLowMs = onePercentLowMs;
					currentSignature = windowSignature;
					if (!settling) {
						selectNextActionLocked(windowSignature, config);
					}
					resetWindowLocked();
					totalEvaluations++;
					return;
				}

				WorldMemoryStorage.ContextMemoryEntry sceneEntry = getOrCreateContextEntryLocked(currentSignature.toStorageKey());
				boolean hasBaseline = sceneEntry.baselineAvgMs > 0.0 && Double.isFinite(sceneEntry.baselineAvgMs);
				boolean shouldRollback = currentAction != LearningAction.BASELINE
					&& hasBaseline
					&& (avgFrameMs > sceneEntry.baselineAvgMs * 1.12
						|| onePercentLowMs > sceneEntry.baselineOnePercentLowMs * 1.15
						|| diagDelta.fallbacksTriggered() > 0L);

				if (shouldRollback) {
					if (currentSignature != null) {
						WorldMemoryStorage.ContextMemoryEntry entry =
							getOrCreateContextEntryLocked(currentSignature.toStorageKey());
						int idx = currentAction.ordinal();
						entry.qValues[idx] = Math.max(-2.0, entry.qValues[idx] - 0.35);
						entry.actionCounts[idx]++;
						entry.totalVisits++;
						entry.lastUsedEpochMs = System.currentTimeMillis();
						memoryDirty = true;
					}
					LearningAction revertTo = (previousSafeAction != currentAction)
						? previousSafeAction
						: LearningAction.BASELINE;
					currentAction = revertTo;
					activeAdjustments = LearnedRuntimeAdjustments.fromAction(revertTo, aggr);
					actionCooldownWindows = ROLLBACK_COOLDOWN_WINDOWS;
					settleWindows = 1;
					rollbackCount++;
					lastReward = -0.35;
					prevWindowAvgMs = avgFrameMs;
					prevWindowOnePercentLowMs = onePercentLowMs;
				} else {
					if (currentSignature != null) {
						updateReinforcementModelLocked(
							currentSignature,
							currentAction,
							avgFrameMs,
							onePercentLowMs,
							worstSpikeMs,
							hitches,
							n,
							diagDelta,
							config
						);
					}
					prevWindowAvgMs = avgFrameMs;
					prevWindowOnePercentLowMs = onePercentLowMs;
					currentSignature = windowSignature;
					selectNextActionLocked(windowSignature, config);
				}

				resetWindowLocked();

				totalEvaluations++;
				evaluationsSinceSave++;
				if (evaluationsSinceSave >= 8) {
					saveIfDirtyLocked(false);
					evaluationsSinceSave = 0;
				}
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] WorldPatternLearner evaluation fallback triggered.", t);
			activeAdjustments = LearnedRuntimeAdjustments.NEUTRAL;
		} finally {
			lastEvalCostMs = (System.nanoTime() - evalStartNanos) / 1_000_000.0;
		}
	}

	private void updateReinforcementModelLocked(
		WorldSceneSignature signature,
		LearningAction action,
		double avgFrameMs,
		double onePercentLowMs,
		double worstSpikeMs,
		int hitches,
		int frames,
		ButterDiagnostics.Delta diagDelta,
		ButterConfig config
	) {
		if (!Double.isFinite(avgFrameMs) || !Double.isFinite(onePercentLowMs) || !Double.isFinite(worstSpikeMs)) {
			return;
		}
		WorldMemoryStorage.ContextMemoryEntry entry = getOrCreateContextEntryLocked(signature.toStorageKey());
		if (entry.baselineAvgMs <= 0.0 || !Double.isFinite(entry.baselineAvgMs)) {
			entry.baselineAvgMs = avgFrameMs;
			entry.baselineOnePercentLowMs = onePercentLowMs;
		}
		if (action == LearningAction.BASELINE) {
			// The reference moves only with what the user's own settings measure; letting it follow
			// every action would pull each action's gain towards zero.
			entry.baselineAvgMs = entry.baselineAvgMs * 0.75 + avgFrameMs * 0.25;
			entry.baselineOnePercentLowMs = entry.baselineOnePercentLowMs * 0.75 + onePercentLowMs * 0.25;
			windowsSinceBaseline = 0;
		}

		// Reward favors reduced average frametime, better 1% low, and Stage 1-5 real work reduction.
		double avgGain = (entry.baselineAvgMs - avgFrameMs) / Math.max(1.0, entry.baselineAvgMs);
		double lowGain = (entry.baselineOnePercentLowMs - onePercentLowMs) / Math.max(1.0, entry.baselineOnePercentLowMs);
		long savedWork = diagDelta.sectionsCulledByVisGraph()
			+ diagDelta.translucentSortsSkippedByTrigger()
			+ diagDelta.culledBlockEntities()
			+ diagDelta.debouncedSectionRebuilds();
		double diagSignal = Math.min(0.15, savedWork * 0.0005)
			- (diagDelta.fallbacksTriggered() > 0L ? 0.6 : 0.0);
		double spikeThresholdMs = Math.max(12.0, config.pacing.targetFrameTimeMs * 1.35);
		double spikePenalty = worstSpikeMs > spikeThresholdMs
			? Math.min(1.5, (worstSpikeMs - spikeThresholdMs) / spikeThresholdMs)
			: 0.0;

		// Each hitch in the window (a frame far above the window's median) costs reward.
		double hitchPenalty = Math.min(1.0, hitches * 0.15 + hitches / (double) Math.max(1, frames) * 4.0);
		double rawReward = avgGain * 1.4 + lowGain * 2.0 + diagSignal - spikePenalty * 0.5 - hitchPenalty;
		double reward = Double.isFinite(rawReward) ? Math.max(-2.0, Math.min(2.0, rawReward)) : 0.0;
		lastReward = reward;

		int idx = action.ordinal();
		double lr = Math.max(0.01, Math.min(0.50, config.learning.learningRate));
		entry.qValues[idx] = entry.qValues[idx] + lr * (reward - entry.qValues[idx]);
		entry.actionCounts[idx]++;
		entry.totalVisits++;
		entry.lastUsedEpochMs = System.currentTimeMillis();
		memoryDirty = true;
	}

	private void selectNextActionLocked(WorldSceneSignature signature, ButterConfig config) {
		if (actionCooldownWindows > 0) {
			actionCooldownWindows--;
			return;
		}

		WorldMemoryStorage.ContextMemoryEntry entry = getOrCreateContextEntryLocked(signature.toStorageKey());
		LearningAggressiveness aggr = config.learning.aggressiveness != null
			? config.learning.aggressiveness
			: LearningAggressiveness.MEDIUM;

		LearningAction[] actions = LearningAction.values();
		windowsSinceBaseline++;
		boolean exploring;
		LearningAction chosen;
		if (windowsSinceBaseline >= BASELINE_RECHECK_WINDOWS && currentAction != LearningAction.BASELINE) {
			// Re-measure the user's own settings now and then, so the reference follows the world.
			exploring = true;
			chosen = LearningAction.BASELINE;
		} else {
			// Upper-confidence choice: actions tried less get a bonus, so every action is measured
			// before the learner settles, and a bad one stops being tried once it is known.
			double c = 0.25 + aggr.getInitialEpsilon();
			double logVisits = Math.log(entry.totalVisits + 2.0);
			int bestIdx = 0;
			double bestScore = Double.NEGATIVE_INFINITY;
			for (int i = 0; i < actions.length; i++) {
				double score = entry.qValues[i] + c * Math.sqrt(logVisits / (entry.actionCounts[i] + 1.0));
				if (score > bestScore) {
					bestScore = score;
					bestIdx = i;
				}
			}
			chosen = actions[bestIdx];
			exploring = chosen != bestActionFromEntry(entry, actions);
		}

		if (!exploring && chosen != currentAction) {
			double currentQ = entry.qValues[currentAction.ordinal()];
			double chosenQ = entry.qValues[chosen.ordinal()];
			double requiredMargin = (currentAction == LearningAction.BASELINE) ? 0.02 : ACTION_SWITCH_HYSTERESIS;
			if (chosenQ <= currentQ + requiredMargin) {
				chosen = currentAction;
			}
		}

		if (chosen != currentAction) {
			if (lastReward >= -0.05) {
				this.previousSafeAction = this.currentAction;
			}
			this.actionCooldownWindows = SWITCH_COOLDOWN_WINDOWS;
			this.settleWindows = 1;
		}
		this.currentAction = chosen;
		this.activeAdjustments = LearnedRuntimeAdjustments.fromAction(chosen, aggr);
	}

	private void applyBestKnownPolicyLocked(WorldSceneSignature signature, ButterConfig config) {
		if (memoryData == null || !config.learning.adaptiveLearningEnabled) {
			activeAdjustments = LearnedRuntimeAdjustments.NEUTRAL;
			return;
		}
		WorldMemoryStorage.ContextMemoryEntry entry = memoryData.contexts.get(signature.toStorageKey());
		if (entry == null || entry.totalVisits == 0) {
			currentAction = LearningAction.BASELINE;
			activeAdjustments = LearnedRuntimeAdjustments.NEUTRAL;
			return;
		}
		LearningAction best = bestActionFromEntry(entry, LearningAction.values());
		currentAction = best;
		activeAdjustments = LearnedRuntimeAdjustments.fromAction(best, config.learning.aggressiveness);
	}

	private static LearningAction bestActionFromEntry(
		WorldMemoryStorage.ContextMemoryEntry entry,
		LearningAction[] actions
	) {
		int bestIdx = 0;
		double bestQ = entry.qValues[0];
		for (int i = 1; i < actions.length; i++) {
			if (entry.qValues[i] > bestQ) {
				bestQ = entry.qValues[i];
				bestIdx = i;
			}
		}
		return actions[bestIdx];
	}

	private WorldMemoryStorage.ContextMemoryEntry getOrCreateContextEntryLocked(String key) {
		WorldMemoryStorage.ContextMemoryEntry entry = memoryData.contexts.get(key);
		if (entry == null) {
			entry = new WorldMemoryStorage.ContextMemoryEntry();
			memoryData.contexts.put(key, entry);
			memoryData.evictIfNeeded();
		}
		return entry;
	}

	private double computeCameraSpeedBlocksPerSec(Minecraft client, double elapsedSeconds) {
		double x = client.player.getX();
		double y = client.player.getY();
		double z = client.player.getZ();
		if (!prevCamValid) {
			prevCamValid = true;
			prevCamX = x;
			prevCamY = y;
			prevCamZ = z;
			return 0.0;
		}
		double dx = x - prevCamX;
		double dy = y - prevCamY;
		double dz = z - prevCamZ;
		prevCamX = x;
		prevCamY = y;
		prevCamZ = z;
		return Math.sqrt(dx * dx + dy * dy + dz * dz) / elapsedSeconds;
	}

	private void resetWindowLocked() {
		windowFrameCount = 0;
		windowWriteIndex = 0;
		windowStartNanos = System.nanoTime();
		visibleBlockEntityCounter.set(0);
		particleSpawnCounter.set(0);
		lastWindowDiagnostics = ButterDiagnostics.getInstance().captureSnapshot();
	}

	private void scheduleAsyncMemoryLoadLocked(String worldKey, String dimensionId) {
		long generation = ++this.loadGeneration;
		this.asyncLoadInFlight = true;
		try {
			memorySaveExecutor.execute(() -> {
				WorldMemoryStorage.WorldMemoryData loaded = WorldMemoryStorage.load(worldKey, dimensionId);
				synchronized (stateLock) {
					if (generation != this.loadGeneration) {
						return;
					}
					this.asyncLoadInFlight = false;
					if (loaded != null) {
						if (this.memoryData != null && this.memoryData.contexts != null && !this.memoryData.contexts.isEmpty()) {
							loaded.contexts.putAll(this.memoryData.contexts);
							loaded.evictIfNeeded();
						}
						this.memoryData = loaded;
						this.memoryDirty = false;
						if (this.currentSignature != null) {
							applyBestKnownPolicyLocked(this.currentSignature, ButterConfigManager.get());
						}
					}
				}
			});
		} catch (Throwable t) {
			this.asyncLoadInFlight = false;
			ButterClientMod.LOGGER.warn("[Butter] Failed to schedule async world memory load.", t);
		}
	}

	private Future<?> saveIfDirtyLocked(boolean synchronous) {
		if (!memoryDirty || memoryData == null) {
			return null;
		}
		if (!ButterConfigManager.get().learning.persistLearnedWeights) {
			return null;
		}
		WorldMemoryStorage.WorldMemoryData snapshot = memoryData.deepCopy();
		memoryDirty = false;
		try {
			if (synchronous) {
				return memorySaveExecutor.submit(() -> WorldMemoryStorage.save(snapshot));
			}
			memorySaveExecutor.execute(() -> WorldMemoryStorage.save(snapshot));
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Failed to schedule Butter world memory save.", t);
		}
		return null;
	}

	private static void awaitPendingFlush(Future<?> pendingFlush) {
		if (pendingFlush == null) {
			return;
		}
		try {
			pendingFlush.get(500L, TimeUnit.MILLISECONDS);
		} catch (Exception e) {
			ButterClientMod.LOGGER.warn("[Butter] Timed out flushing Butter world memory save.", e);
		}
	}

	/**
	 * Clears in-memory learned weights immediately and deletes persisted memory asynchronously.
	 */
	public boolean resetCurrentWorldMemory() {
		String worldKeyToDelete;
		synchronized (stateLock) {
			this.loadGeneration++;
			this.asyncLoadInFlight = false;
			String worldKey = this.currentWorldKey;
			if ((worldKey == null || worldKey.isBlank()) && Minecraft.getInstance() != null) {
				worldKey = WorldMemoryStorage.resolveWorldKey(Minecraft.getInstance());
			}
			worldKeyToDelete = worldKey;
			this.memoryData = new WorldMemoryDataHolderHelper(worldKey, currentDimensionId).create();
			this.memoryDirty = false;
			this.activeAdjustments = LearnedRuntimeAdjustments.NEUTRAL;
			this.currentAction = LearningAction.BASELINE;
			this.previousSafeAction = LearningAction.BASELINE;
			this.prevWindowAvgMs = 0.0;
			this.prevWindowOnePercentLowMs = 0.0;
			this.actionCooldownWindows = 0;
			this.lastReward = 0.0;
			this.totalEvaluations = 0L;
			this.rollbackCount = 0L;
			resetWindowLocked();
		}
		if (worldKeyToDelete == null || worldKeyToDelete.isBlank()) {
			return false;
		}
		try {
			memorySaveExecutor.execute(() -> WorldMemoryStorage.deleteWorldMemory(worldKeyToDelete));
			return true;
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Failed to schedule async world memory reset.", t);
			return false;
		}
	}

	public List<Component> buildStatusChatLines() {
		ButterConfig config = ButterConfigManager.get();
		synchronized (stateLock) {
			int contexts = memoryData != null && memoryData.contexts != null ? memoryData.contexts.size() : 0;
			Component sigComp = currentSignature != null
				? Component.literal(currentSignature.toShortSummary())
				: Component.translatable("butter.learn.status.waiting");
			Component stateComp = Component.translatable(
				config.learning.adaptiveLearningEnabled ? "butter.learn.status.active" : "butter.learn.status.paused"
			);
			return List.of(
				Component.translatable("butter.learn.status.title").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD),
				Component.translatable(
					"butter.learn.status.state",
					stateComp,
					config.learning.aggressiveness.getDisplayNameComponent(),
					currentWorldKey
				).withStyle(ChatFormatting.GREEN),
				Component.translatable("butter.learn.status.context", sigComp).withStyle(ChatFormatting.AQUA),
				Component.translatable(
					"butter.learn.status.action",
					currentAction.getDisplayNameComponent(),
					String.format(Locale.ROOT, "%+.3f", lastReward)
				).withStyle(ChatFormatting.YELLOW),
				Component.translatable(
					"butter.learn.status.stats",
					Integer.toString(contexts),
					Long.toString(totalEvaluations),
					Long.toString(rollbackCount),
					String.format(Locale.ROOT, "%.4f", lastEvalCostMs)
				).withStyle(ChatFormatting.GRAY)
			);
		}
	}

	private record WorldMemoryDataHolderHelper(String worldKey, String dimensionId) {
		private WorldMemoryStorage.WorldMemoryData create() {
			return new WorldMemoryStorage.WorldMemoryData(worldKey, dimensionId);
		}
	}
}
