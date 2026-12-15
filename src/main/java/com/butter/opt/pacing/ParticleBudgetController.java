package com.butter.opt.pacing;

import com.butter.learning.WorldPatternLearner;
import com.butter.metrics.ButterDiagnostics;
import com.butter.mixin.pacing.ParticleEngineAccessor;
import com.butter.opt.visibility.ViewDrivenVisibilityEngine;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;
import net.minecraft.core.SectionPos;
import net.minecraft.core.particles.ParticleLimit;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Optional;
import java.util.Queue;

/**
 * Manages particle spawn culling, section-visibility checks, frame-budgeted particle updates,
 * and O(1) swap-remove dead particle compaction on the client/render thread without
 * per-tick list reallocations.
 */
public final class ParticleBudgetController {
	private long hiddenTickCounter;
	private static final double SECTION_VIS_THRESHOLD_SQ = 24.0 * 24.0;
	private static final int NORMAL_TICK_CAP_PER_GROUP = 512;
	private static final int OVER_BUDGET_TICK_CAP_PER_GROUP = 128;

	private static final ParticleBudgetController INSTANCE = new ParticleBudgetController();

	private final ArrayList<Particle> swapScratch = new ArrayList<>(512);

	private ParticleBudgetController() {
	}

	public static ParticleBudgetController getInstance() {
		return INSTANCE;
	}

	/**
	 * Skips creating cosmetic particles when {@link FramePacingBudget} is over budget
	 * or when the spawn position lies in an occluded/invisible section beyond 24 blocks.
	 */
	public boolean shouldSkipCreateParticle(double x, double y, double z) {
		FramePacingBudget pacing = FramePacingBudget.getInstance();
		if (pacing.shouldDeferCosmeticParticle()) {
			ButterDiagnostics.getInstance().recordSkippedParticleUpdate();
			return true;
		}
		if (!pacing.isEnabled()) {
			return false;
		}
		if (!isPositionVisibleOrNear(x, y, z)) {
			ButterDiagnostics.getInstance().recordSkippedParticleUpdate();
			return true;
		}
		return false;
	}

	/**
	 * Ticks particles in {@code queue} using an O(1) swap-remove compaction loop over
	 * {@link #swapScratch} and enforces section visibility + {@link FramePacingBudget} limits.
	 *
	 * @return {@code true} if handled cleanly (caller may cancel vanilla iterator loop)
	 */
	@SuppressWarnings("unchecked")
	public <P extends Particle> boolean tickGroupWithSwapRemove(
		ParticleEngineAccessor engineAccess,
		Queue<P> queue
	) {
		if (queue == null || queue.size() < 32) {
			return false;
		}
		FramePacingBudget pacing = FramePacingBudget.getInstance();
		if (!pacing.isEnabled()) {
			return false;
		}

		swapScratch.clear();
		while (!queue.isEmpty()) {
			P polled = queue.poll();
			if (polled != null) {
				swapScratch.add(polled);
			}
		}

		int size = swapScratch.size();
		if (size == 0) {
			return true;
		}

		long groupTick = ++hiddenTickCounter;
		int tickCap = pacing.isOverFrameBudget() ? OVER_BUDGET_TICK_CAP_PER_GROUP : NORMAL_TICK_CAP_PER_GROUP;
		int tickedCount = 0;
		int hiddenTicked = 0;
		Vec3 camPos = getCameraPosSafe();
		ViewDrivenVisibilityEngine vis = ViewDrivenVisibilityEngine.getInstance();
		com.butter.opt.visibility.SectionOcclusionOracle occlusion = com.butter.opt.visibility.SectionOcclusionOracle.getInstance();
		ButterDiagnostics diagnostics = ButterDiagnostics.getInstance();

		int i = 0;
		while (i < size) {
			Particle particle = swapScratch.get(i);
			if (!particle.isAlive()) {
				size = swapRemoveDead(engineAccess, particle, i, size);
				continue;
			}

			// Particles near the camera or in a visible section always tick: skipping one freezes it on
			// screen. Only hidden ones are thinned: 1 tick in 4, and at most tickCap of them per tick.
			boolean skipUpdate = false;
			if (camPos != null) {
				AABB bb = particle.getBoundingBox();
				if (bb != null) {
					double px = (bb.minX + bb.maxX) * 0.5;
					double py = (bb.minY + bb.maxY) * 0.5;
					double pz = (bb.minZ + bb.maxZ) * 0.5;
					double dx = px - camPos.x;
					double dy = py - camPos.y;
					double dz = pz - camPos.z;
					if ((dx * dx + dy * dy + dz * dz) > SECTION_VIS_THRESHOLD_SQ) {
						long secNode = SectionPos.asLong(
							SectionPos.blockToSectionCoord(px),
							SectionPos.blockToSectionCoord(py),
							SectionPos.blockToSectionCoord(pz)
						);
						if (!vis.isSectionVisibleOrNear(secNode) || occlusion.isSectionHidden(secNode)) {
							// Hidden: tick 1 in 4 so it still ages and dies instead of piling up.
							if (((groupTick + i) & 3) != 0 || hiddenTicked >= tickCap) {
								skipUpdate = true;
							} else {
								hiddenTicked++;
							}
						}
					}
				}
			}

			if (skipUpdate) {
				diagnostics.recordSkippedParticleUpdate();
				i++;
				continue;
			}

			particle.tick();
			tickedCount++;
			if (!particle.isAlive()) {
				size = swapRemoveDead(engineAccess, particle, i, size);
			} else {
				i++;
			}
		}

		for (int j = 0; j < size; j++) {
			queue.add((P) swapScratch.get(j));
		}
		swapScratch.clear();
		return true;
	}

	/**
	 * Checks whether a particle is alive and in a visible (or near) section prior to extraction.
	 */
	public boolean isParticleVisibleForExtraction(Particle particle) {
		if (particle == null || !particle.isAlive()) {
			return false;
		}
		AABB bb = particle.getBoundingBox();
		if (bb == null) {
			return true;
		}
		double px = (bb.minX + bb.maxX) * 0.5;
		double py = (bb.minY + bb.maxY) * 0.5;
		double pz = (bb.minZ + bb.maxZ) * 0.5;
		return isPositionVisibleOrNear(px, py, pz);
	}

	public void onRecordSpawn() {
		WorldPatternLearner.getInstance().recordParticleSpawn();
	}

	private int swapRemoveDead(ParticleEngineAccessor engineAccess, Particle particle, int index, int currentSize) {
		if (engineAccess != null) {
			Optional<ParticleLimit> limit = particle.getParticleLimit();
			if (limit.isPresent()) {
				engineAccess.butter$updateCount(limit.get(), -1);
			}
		}
		int lastIdx = currentSize - 1;
		if (index != lastIdx) {
			swapScratch.set(index, swapScratch.get(lastIdx));
		}
		swapScratch.remove(lastIdx);
		return lastIdx;
	}

	private static boolean isPositionVisibleOrNear(double x, double y, double z) {
		Vec3 camPos = getCameraPosSafe();
		if (camPos == null) {
			return true;
		}
		double dx = x - camPos.x;
		double dy = y - camPos.y;
		double dz = z - camPos.z;
		if ((dx * dx + dy * dy + dz * dz) <= SECTION_VIS_THRESHOLD_SQ) {
			return true;
		}
		long secNode = SectionPos.asLong(
			SectionPos.blockToSectionCoord(x),
			SectionPos.blockToSectionCoord(y),
			SectionPos.blockToSectionCoord(z)
		);
		// Butter's view-driven filter only judges sections while underground; the occlusion graph
		// (plus cave culling) also hides sections behind terrain when the camera is outdoors.
		return ViewDrivenVisibilityEngine.getInstance().isSectionVisibleOrNear(secNode)
			&& !com.butter.opt.visibility.SectionOcclusionOracle.getInstance().isSectionHidden(secNode);
	}

	private static Vec3 getCameraPosSafe() {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.gameRenderer == null) {
			return null;
		}
		Camera cam = mc.gameRenderer.mainCamera();
		return cam != null ? cam.position() : null;
	}
}
