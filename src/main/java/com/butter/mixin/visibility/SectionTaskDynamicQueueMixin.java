package com.butter.mixin.visibility;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.opt.visibility.TaskOrder;
import com.butter.opt.visibility.ViewDrivenVisibilityEngine;
import com.butter.opt.visibility.VisibilityContextTracker;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionTaskDynamicQueue;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * Weights {@link SectionTaskDynamicQueue#poll} toward subchunks in the player's line of sight.
 *
 * <p>{@code poll} and {@code add} are synchronized: while a worker is inside {@code poll}, the
 * render thread blocks in {@code compileSections} trying to enqueue. Vanilla scans the whole queue
 * on every poll and drops cancelled tasks one by one (each removal shifts the list), so at high
 * render distances, and when leaving a world (every task cancelled at once), workers hold the lock
 * for a long time and the render thread stalls. Here cancelled tasks go in one pass, and a large
 * queue is sorted once (again when tasks were added and 100 ms passed, or the camera moved 16
 * blocks) and then served from its end, so a poll is short. A worker never refuses work: whenever a
 * live task is queued, one is returned. Distant tasks are only demoted (picked after nearer ones).
 */
@Mixin(value = SectionTaskDynamicQueue.class, priority = 1100)
public abstract class SectionTaskDynamicQueueMixin {
	/** Sections farther than this (squared, from the camera) are demoted when deferral is on. */
	@Unique
	private static final double BUTTER$DISTANT_SQ = 96.0 * 96.0;
	/** Up to this many tasks, every poll scans the queue for the best one. */
	@Unique
	private static final int BUTTER$SCAN_LIMIT = 512;
	@Unique
	private static final long BUTTER$RESORT_NANOS = 100_000_000L;
	@Unique
	private static final long BUTTER$RESORT_MAX_NANOS = 1_000_000_000L;
	@Unique
	private static final double BUTTER$RESORT_MOVE_SQ = 16.0 * 16.0;
	@Unique
	private static final double BUTTER$DEMOTED = 1.0e15;

	@Shadow
	private int recompileQuota;

	@Shadow
	@Final
	private List<SectionRenderDispatcher.RenderSection.SectionTask> tasks;

	@Shadow
	protected abstract SectionRenderDispatcher.RenderSection.SectionTask removeTaskByIndex(int index);

	@Unique
	private boolean butter$sorted;
	@Unique
	private int butter$addsSinceSort;
	@Unique
	private long butter$sortedAt;
	@Unique
	private double butter$sortX;
	@Unique
	private double butter$sortY;
	@Unique
	private double butter$sortZ;
	@Unique
	private double[] butter$keys = new double[0];
	/** Reused for each sort (cleared after it, so it holds no task). */
	@Unique
	private Object[] butter$items = new Object[0];

	@Inject(method = "add", at = @At("HEAD"))
	private void butter$countAdd(SectionRenderDispatcher.RenderSection.SectionTask task, CallbackInfo ci) {
		this.butter$addsSinceSort++;
	}

	@Inject(method = "poll", at = @At("HEAD"), cancellable = true)
	private void butter$pollViewWeighted(
		Vec3 cameraPos,
		CallbackInfoReturnable<SectionRenderDispatcher.RenderSection.SectionTask> cir
	) {
		if (cameraPos == null || tasks == null || tasks.isEmpty() || VisibilityContextTracker.usesVanillaBuildOrder()) {
			return;
		}
		try {
			boolean demoteDistant = ButterConfigManager.get().vulkanChunk.deferDistantChunkMeshing;
			if (tasks.size() > BUTTER$SCAN_LIMIT) {
				cir.setReturnValue(butter$pollSorted(cameraPos, demoteDistant));
				return;
			}
			this.butter$sorted = false;
			butter$dropCancelled();
			cir.setReturnValue(butter$pollScan(cameraPos, demoteDistant));
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] View-weighted queue fallback triggered due to error.", t);
		}
	}

	@Unique
	private static boolean butter$cancelled(SectionRenderDispatcher.RenderSection.SectionTask task) {
		return task == null || ((SectionTaskAccessor) task).butter$getIsCancelled().get();
	}

	/** Removes every cancelled task in one pass, keeping the order of the rest. */
	@Unique
	private void butter$dropCancelled() {
		int n = tasks.size();
		int kept = 0;
		for (int i = 0; i < n; i++) {
			SectionRenderDispatcher.RenderSection.SectionTask task = tasks.get(i);
			if (!butter$cancelled(task)) {
				if (kept != i) {
					tasks.set(kept, task);
				}
				kept++;
			}
		}
		if (kept < n) {
			tasks.subList(kept, n).clear();
		}
	}

	@Unique
	private SectionRenderDispatcher.RenderSection.SectionTask butter$pollScan(Vec3 cameraPos, boolean demoteDistant) {
		ViewDrivenVisibilityEngine engine = ViewDrivenVisibilityEngine.getInstance();
		int bestNormalIndex = -1;
		int bestRecompileIndex = -1;
		int bestDistantIndex = -1;
		double bestNormalScore = Double.MAX_VALUE;
		double bestRecompileScore = Double.MAX_VALUE;
		double bestDistantScore = Double.MAX_VALUE;
		for (int index = 0, n = tasks.size(); index < n; index++) {
			SectionRenderDispatcher.RenderSection.SectionTask task = tasks.get(index);
			BlockPos origin = task.getRenderOrigin();
			if (origin == null) {
				continue;
			}
			double score = engine.scoreSectionTask(origin, cameraPos);
			if (demoteDistant && butter$distSq(origin, cameraPos) > BUTTER$DISTANT_SQ) {
				if (score < bestDistantScore) {
					bestDistantScore = score;
					bestDistantIndex = index;
				}
				continue;
			}
			if (task.isRecompile()) {
				if (score < bestRecompileScore) {
					bestRecompileScore = score;
					bestRecompileIndex = index;
				}
			} else if (score < bestNormalScore) {
				bestNormalScore = score;
				bestNormalIndex = index;
			}
		}

		boolean hasRecompile = bestRecompileIndex >= 0;
		boolean hasNormal = bestNormalIndex >= 0;
		if (!hasRecompile && !hasNormal) {
			// Only distant (or no live) tasks left: build the best of them now rather than leave the
			// worker idle; null only when nothing live remains.
			recompileQuota = 2;
			return bestDistantIndex >= 0 ? removeTaskByIndex(bestDistantIndex) : null;
		}
		if (hasRecompile && (!hasNormal || (recompileQuota > 0 && bestRecompileScore < bestNormalScore))) {
			recompileQuota--;
			return removeTaskByIndex(bestRecompileIndex);
		}
		recompileQuota = 2;
		return removeTaskByIndex(bestNormalIndex);
	}

	/** Large queue: sorted now and then (best task last), served from the end. */
	@Unique
	private SectionRenderDispatcher.RenderSection.SectionTask butter$pollSorted(Vec3 cameraPos, boolean demoteDistant) {
		long now = System.nanoTime();
		double mx = cameraPos.x - this.butter$sortX;
		double my = cameraPos.y - this.butter$sortY;
		double mz = cameraPos.z - this.butter$sortZ;
		boolean resort = !this.butter$sorted
			|| mx * mx + my * my + mz * mz > BUTTER$RESORT_MOVE_SQ
			// New tasks wait at the end (served first, unsorted) until they are a quarter of the queue
			// or a second passed: re-sorting tens of thousands of tasks every 100 ms held the lock
			// long enough to stall the render thread adding tasks (world exit panorama capture).
			|| (this.butter$addsSinceSort > 0 && now - this.butter$sortedAt > BUTTER$RESORT_NANOS
				&& (this.butter$addsSinceSort * 4L >= tasks.size() || now - this.butter$sortedAt > BUTTER$RESORT_MAX_NANOS));
		if (resort) {
			butter$dropCancelled();
			int n = tasks.size();
			if (this.butter$keys.length < n) {
				this.butter$keys = new double[Math.max(n, this.butter$keys.length * 2)];
			}
			double[] keys = this.butter$keys;
			if (this.butter$items.length < n) {
				this.butter$items = new Object[Math.max(n, this.butter$items.length * 2)];
			}
			Object[] items = this.butter$items;
			for (int i = 0; i < n; i++) {
				items[i] = tasks.get(i);
			}
			ViewDrivenVisibilityEngine engine = ViewDrivenVisibilityEngine.getInstance();
			for (int i = 0; i < n; i++) {
				BlockPos origin = ((SectionRenderDispatcher.RenderSection.SectionTask) items[i]).getRenderOrigin();
				if (origin == null) {
					keys[i] = Double.MAX_VALUE;
					continue;
				}
				double key = engine.scoreSectionTask(origin, cameraPos);
				if (demoteDistant && butter$distSq(origin, cameraPos) > BUTTER$DISTANT_SQ) {
					key += BUTTER$DEMOTED;
				}
				keys[i] = key;
			}
			TaskOrder.sortDescending(keys, items, n);
			for (int i = 0; i < n; i++) {
				@SuppressWarnings("unchecked")
				SectionRenderDispatcher.RenderSection.SectionTask task = (SectionRenderDispatcher.RenderSection.SectionTask) items[i];
				tasks.set(i, task);
				items[i] = null;
			}
			this.butter$sorted = true;
			this.butter$addsSinceSort = 0;
			this.butter$sortedAt = now;
			this.butter$sortX = cameraPos.x;
			this.butter$sortY = cameraPos.y;
			this.butter$sortZ = cameraPos.z;
		}
		recompileQuota = 2;
		// Tasks added since the sort sit at the end and go first: they are the ones the render
		// thread just asked for, nearest first. Cancelled ones are skipped on the way.
		while (!tasks.isEmpty()) {
			SectionRenderDispatcher.RenderSection.SectionTask task = tasks.remove(tasks.size() - 1);
			if (!butter$cancelled(task)) {
				return task;
			}
		}
		return null;
	}

	@Unique
	private static double butter$distSq(BlockPos origin, Vec3 cameraPos) {
		double dx = origin.getX() + 8.0 - cameraPos.x;
		double dy = origin.getY() + 8.0 - cameraPos.y;
		double dz = origin.getZ() + 8.0 - cameraPos.z;
		return dx * dx + dy * dy + dz * dz;
	}
}
