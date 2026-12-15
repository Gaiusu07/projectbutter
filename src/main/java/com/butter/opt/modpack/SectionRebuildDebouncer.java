package com.butter.opt.modpack;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.learning.WorldPatternLearner;
import com.butter.metrics.ButterDiagnostics;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;

/**
 * Debounces high-frequency visual chunk rebuilds caused by modded machines, cables, pipes,
 * belts, and fluid updates within a configurable tick window without delaying server ticks.
 */
public final class SectionRebuildDebouncer {
	private static final int MAX_FLUSHES_PER_TICK = 16;
	/**
	 * Sections within this many sections of the camera (Chebyshev) are never delayed. Changes there
	 * are the ones the player causes or stands next to (foliage pushed aside while walking, a door,
	 * a lever, a mob pushing through grass beside you), and vanilla treats them as urgent too; a
	 * delay of a few ticks there reads as stutter. Machines and pipes further away still coalesce.
	 */
	private static final int NEAR_CAMERA_SECTIONS = 2;
	private static final SectionRebuildDebouncer INSTANCE = new SectionRebuildDebouncer();

	private final Object lock = new Object();
	private final Long2LongOpenHashMap lastRebuildTickBySection = new Long2LongOpenHashMap();
	private final LongOpenHashSet deferredSections = new LongOpenHashSet();
	private final ThreadLocal<Boolean> flushingDeferred = ThreadLocal.withInitial(() -> Boolean.FALSE);
	private long[] dueScratch = new long[64];

	private SectionRebuildDebouncer() {
		lastRebuildTickBySection.defaultReturnValue(Long.MIN_VALUE);
	}

	public static SectionRebuildDebouncer getInstance() {
		return INSTANCE;
	}

	/**
	 * Decides whether a client-side {@code setBlocksDirty} visual rebuild should be coalesced
	 * into the per-section debounce window.
	 */
	public boolean shouldDeferBlockDirty(
		ClientLevel level,
		BlockPos pos,
		BlockState oldState,
		BlockState newState
	) {
		if (Boolean.TRUE.equals(flushingDeferred.get()) || level == null || pos == null) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled
			|| !config.modpackEntities.modpackAutoCompat
			|| !config.modpackEntities.debounceMachineVisualRebuilds) {
			return false;
		}
		// Never delay actual block placement/destruction (block type changes).
		if (oldState != null && newState != null && oldState.getBlock() != newState.getBlock()) {
			return false;
		}
		if (nearCamera(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getY()), SectionPos.blockToSectionCoord(pos.getZ()))) {
			return false;
		}
		if (isNamespaceExcluded(level, pos, newState, config.modpackEntities.excludedBlockEntityNamespaces)) {
			return false;
		}

		int windowTicks = WorldPatternLearner.getInstance()
			.getActiveAdjustments()
			.resolveVisualRebuildDebounceTicks(config.modpackEntities.visualRebuildDebounceTicks);
		long currentTick = level.getGameTime();
		long sectionNode = SectionPos.asLong(pos);

		synchronized (lock) {
			long lastTick = lastRebuildTickBySection.get(sectionNode);
			if (lastTick == Long.MIN_VALUE || (currentTick - lastTick) >= windowTicks) {
				lastRebuildTickBySection.put(sectionNode, currentTick);
				deferredSections.remove(sectionNode);
				return false;
			}
			deferredSections.add(sectionNode);
			ButterDiagnostics.getInstance().recordDebouncedSectionRebuild();
			return true;
		}
	}

	/**
	 * Coalesces rapid repeated {@code setSectionDirtyWithNeighbors(sx, sy, sz)} calls from
	 * modded pipes/machines/light engines without delaying the first dirty update on a section.
	 */
	public boolean shouldDeferSectionDirty(ClientLevel level, int sx, int sy, int sz) {
		if (Boolean.TRUE.equals(flushingDeferred.get()) || level == null) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled
			|| !config.modpackEntities.modpackAutoCompat
			|| !config.modpackEntities.debounceMachineVisualRebuilds) {
			return false;
		}
		if (nearCamera(sx, sy, sz)) {
			return false;
		}

		int windowTicks = WorldPatternLearner.getInstance()
			.getActiveAdjustments()
			.resolveVisualRebuildDebounceTicks(config.modpackEntities.visualRebuildDebounceTicks);
		long currentTick = level.getGameTime();
		long sectionNode = SectionPos.asLong(sx, sy, sz);

		synchronized (lock) {
			long lastTick = lastRebuildTickBySection.get(sectionNode);
			if (lastTick == Long.MIN_VALUE || (currentTick - lastTick) >= windowTicks) {
				lastRebuildTickBySection.put(sectionNode, currentTick);
				deferredSections.remove(sectionNode);
				return false;
			}
			deferredSections.add(sectionNode);
			ButterDiagnostics.getInstance().recordDebouncedSectionRebuild();
			return true;
		}
	}

	/**
	 * Flushes any deferred sections once their configured debounce window has elapsed.
	 */
	public void onClientTick(Minecraft client) {
		if (client == null || client.level == null) {
			clear();
			return;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled
			|| !config.modpackEntities.modpackAutoCompat
			|| !config.modpackEntities.debounceMachineVisualRebuilds) {
			flushAllImmediate(client.level);
			return;
		}

		int windowTicks = WorldPatternLearner.getInstance()
			.getActiveAdjustments()
			.resolveVisualRebuildDebounceTicks(config.modpackEntities.visualRebuildDebounceTicks);
		long currentTick = client.level.getGameTime();
		int dueCount = 0;

		synchronized (lock) {
			if (deferredSections.isEmpty()) {
				return;
			}
			int flushLimit = Math.min(MAX_FLUSHES_PER_TICK, deferredSections.size());
			if (dueScratch.length < flushLimit) {
				dueScratch = new long[Math.max(flushLimit, dueScratch.length * 2)];
			}
			LongIterator iterator = deferredSections.iterator();
			while (iterator.hasNext() && dueCount < flushLimit) {
				long sectionNode = iterator.nextLong();
				long lastTick = lastRebuildTickBySection.get(sectionNode);
				if (lastTick == Long.MIN_VALUE || (currentTick - lastTick) >= windowTicks) {
					dueScratch[dueCount++] = sectionNode;
					iterator.remove();
					lastRebuildTickBySection.put(sectionNode, currentTick);
				}
			}
		}

		if (dueCount > 0) {
			dispatchDirtySections(client.level, dueScratch, dueCount);
		}
	}

	private void flushAllImmediate(ClientLevel level) {
		long[] pending;
		int count;
		synchronized (lock) {
			if (deferredSections.isEmpty()) {
				return;
			}
			pending = deferredSections.toLongArray();
			count = pending.length;
			deferredSections.clear();
		}
		dispatchDirtySections(level, pending, count);
	}

	private void dispatchDirtySections(ClientLevel level, long[] sections, int count) {
		flushingDeferred.set(Boolean.TRUE);
		try {
			for (int i = 0; i < count; i++) {
				long node = sections[i];
				level.setSectionDirtyWithNeighbors(
					SectionPos.x(node),
					SectionPos.y(node),
					SectionPos.z(node)
				);
			}
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("Error flushing debounced chunk rebuilds.", t);
		} finally {
			flushingDeferred.set(Boolean.FALSE);
		}
	}

	private static boolean nearCamera(int sx, int sy, int sz) {
		Minecraft mc = Minecraft.getInstance();
		net.minecraft.world.entity.Entity cam = mc.getCameraEntity();
		if (cam == null) {
			return false;
		}
		int cx = SectionPos.blockToSectionCoord(cam.getBlockX());
		int cy = SectionPos.blockToSectionCoord(cam.getBlockY());
		int cz = SectionPos.blockToSectionCoord(cam.getBlockZ());
		return Math.abs(sx - cx) <= NEAR_CAMERA_SECTIONS
			&& Math.abs(sy - cy) <= NEAR_CAMERA_SECTIONS
			&& Math.abs(sz - cz) <= NEAR_CAMERA_SECTIONS;
	}

	private static boolean isNamespaceExcluded(
		ClientLevel level,
		BlockPos pos,
		BlockState state,
		List<String> excludedNamespaces
	) {
		if (excludedNamespaces == null || excludedNamespaces.isEmpty()) {
			return false;
		}
		if (state != null) {
			Identifier blockKey = BuiltInRegistries.BLOCK.getKey(state.getBlock());
			if (blockKey != null && excludedNamespaces.contains(blockKey.getNamespace())) {
				return true;
			}
		}
		BlockEntity blockEntity = level.getBlockEntity(pos);
		if (blockEntity != null) {
			Identifier beKey = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(blockEntity.getType());
			return beKey != null && excludedNamespaces.contains(beKey.getNamespace());
		}
		return false;
	}

	public void clear() {
		synchronized (lock) {
			lastRebuildTickBySection.clear();
			deferredSections.clear();
		}
	}
}
