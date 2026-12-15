package com.butter.opt.visibility;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.learning.LearnedRuntimeAdjustments;
import com.butter.learning.WorldPatternLearner;
import com.butter.metrics.ButterDiagnostics;
import com.butter.mixin.visibility.FrustumAccessor;
import com.butter.mixin.visibility.ViewAreaAccessor;
import com.butter.opt.chunk.region.RenderRegion;
import com.butter.opt.chunk.region.TerrainRenderRegionManager;
import com.butter.opt.entities.BlockEntityCuller;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * View-Driven Visibility Traversal engine.
 * <p>
 * Executes directional bitwise BFS over pre-allocated primitive circular queues reading
 * {@link RenderRegion#visibilityMasks} in O(1), bridges empty-air sections seamlessly via
 * {@link ViewAreaAccessor} and {@link FrustumAccessor}, reuses cached visibility results via
 * {@link CameraMotionHysteresis}, enforces strict {@code MAIN_VIEW}/{@code SHADOW_VIEW} isolation
 * via {@link VisibilityContextTracker}, and applies occluded below-feet culling with
 * {@link PortalOpeningDetector} protection.
 */
public final class ViewDrivenVisibilityEngine {
	private static final ViewDrivenVisibilityEngine INSTANCE = new ViewDrivenVisibilityEngine();
	private static final Direction[] ALL_DIRS = Direction.values();
	private static final int[] OPPOSITE_ORDINAL = new int[ALL_DIRS.length];
	private static final int NON_SOLID_LAYER_MASK;

	static {
		for (int i = 0; i < ALL_DIRS.length; i++) {
			OPPOSITE_ORDINAL[i] = ALL_DIRS[i].getOpposite().ordinal();
		}
		int nonSolid = 0;
		for (ChunkSectionLayer layer : ChunkSectionLayer.values()) {
			if (layer != ChunkSectionLayer.SOLID) {
				nonSolid |= (1 << layer.ordinal());
			}
		}
		NON_SOLID_LAYER_MASK = nonSolid;
	}

	private final CameraMotionHysteresis hysteresis = new CameraMotionHysteresis();
	private final PortalOpeningDetector portalDetector = new PortalOpeningDetector();

	// Zero-allocation primitive traversal buffers for the render thread.
	private final Long2IntOpenHashMap nodeToCandidateIdx = new Long2IntOpenHashMap(4096);
	private final Long2ByteOpenHashMap visitedAirEntryMask = new Long2ByteOpenHashMap(4096);
	private boolean[] acceptedFlags = new boolean[4096];
	private byte[] visitedEntryMasks = new byte[4096];
	private long[] sectionVisMasks = new long[4096];
	private boolean[] portalOrOpenFlags = new boolean[4096];

	// Pre-allocated primitive circular queue (-1 in bfsQueueCandidateIdx denotes empty-air bridge node).
	private long[] bfsQueueNodes = new long[8192];
	private int[] bfsQueueCandidateIdx = new int[8192];
	private byte[] bfsQueueEntryDir = new byte[8192];

	private final List<SectionRenderDispatcher.RenderSection> accepted = new ArrayList<>(2048);
	private final List<SectionRenderDispatcher.RenderSection> cachedAccepted = new ArrayList<>(2048);
	private final LongOpenHashSet cachedAcceptedNodes = new LongOpenHashSet(2048);

	private Object lastOutdoorsLevel = null;
	private int lastOutdoorsBlockX = Integer.MIN_VALUE;
	private int lastOutdoorsBlockY = Integer.MIN_VALUE;
	private int lastOutdoorsBlockZ = Integer.MIN_VALUE;

	private boolean cachedVisibilityValid = false;
	private int cachedInputCount = -1;
	private Object cachedInputFirst = null;
	private Object cachedInputMid = null;
	private Object cachedInputLast = null;
	private int cachedOutputCount = -1;
	private Object cachedOutputFirst = null;
	private Object cachedOutputMid = null;
	private Object cachedOutputLast = null;
	private long cachedCameraSectionNode = 0L;
	private boolean cachedOutdoors = true;
	private boolean cachedBitwise = true;
	private boolean cachedCheckPortals = true;
	private long cachedMinYBits = 0L;
	private long cachedMaxYBits = 0L;
	/** Camera section where the bitwise BFS last ran past its work budget; the filter stays off there. */
	private long bfsOverflowSectionNode = Long.MIN_VALUE;
	private boolean bfsOverflowLogged = false;
	private long cachedUploadEpoch = -1L;

	private volatile double cameraX;
	private volatile double cameraY;
	private volatile double cameraZ;
	private volatile float cameraYaw = 0.0f;
	private volatile float cameraPitch = 0.0f;
	private volatile boolean cameraOutdoors = true;
	private volatile long cameraSectionNode = 0L;
	private volatile boolean cameraUpdated = false;
	private volatile int viewDistance = 12;

	private volatile int lastCandidateCount = 0;
	private volatile int lastAcceptedCount = 0;

	private ViewDrivenVisibilityEngine() {
		this.nodeToCandidateIdx.defaultReturnValue(-1);
		this.visitedAirEntryMask.defaultReturnValue((byte) 0);
	}

	public static ViewDrivenVisibilityEngine getInstance() {
		return INSTANCE;
	}

	/**
	 * Updates camera pose, sky-exposure check, and angular motion hysteresis at the start
	 * of occlusion graph update.
	 */
	public long getCameraSectionNode() {
		return cameraSectionNode;
	}

	public void onCameraUpdate(CameraRenderState cameraState, int viewDistance) {
		if (cameraState == null) {
			return;
		}
		this.viewDistance = Math.max(2, viewDistance);
		this.cameraYaw = Float.isFinite(cameraState.yRot) ? cameraState.yRot : 0.0f;
		this.cameraPitch = Float.isFinite(cameraState.xRot)
			? Math.max(-90.0f, Math.min(90.0f, cameraState.xRot))
			: 0.0f;
		if (cameraState.pos != null) {
			double px = cameraState.pos.x;
			double py = cameraState.pos.y;
			double pz = cameraState.pos.z;
			if (!Double.isFinite(px) || !Double.isFinite(py) || !Double.isFinite(pz)) {
				this.cameraUpdated = false;
				return;
			}
			this.cameraX = px;
			this.cameraY = py;
			this.cameraZ = pz;
		}
		if (cameraState.blockPos != null) {
			this.cameraSectionNode = SectionPos.asLong(cameraState.blockPos);
		} else {
			this.cameraSectionNode = SectionPos.asLong(
				SectionPos.posToSectionCoord(cameraX),
				SectionPos.posToSectionCoord(cameraY),
				SectionPos.posToSectionCoord(cameraZ)
			);
		}

		Minecraft mc = Minecraft.getInstance();
		if (mc != null && mc.level != null) {
			BlockPos camPos = cameraState.blockPos != null
				? cameraState.blockPos
				: BlockPos.containing(cameraX, cameraY, cameraZ);
			int bx = camPos.getX();
			int by = camPos.getY();
			int bz = camPos.getZ();
			if (mc.level != lastOutdoorsLevel
				|| bx != lastOutdoorsBlockX
				|| by != lastOutdoorsBlockY
				|| bz != lastOutdoorsBlockZ) {
				this.cameraOutdoors = isCameraOutdoors(mc.level, camPos);
				this.lastOutdoorsLevel = mc.level;
				this.lastOutdoorsBlockX = bx;
				this.lastOutdoorsBlockY = by;
				this.lastOutdoorsBlockZ = bz;
			}
		} else {
			this.cameraOutdoors = true;
			this.lastOutdoorsLevel = null;
			this.lastOutdoorsBlockX = Integer.MIN_VALUE;
		}

		this.hysteresis.update(cameraState);
		BlockEntityCuller.getInstance().updateFrustum(cameraState.cullFrustum);
		this.cameraUpdated = true;
	}

	private static boolean isCameraOutdoors(net.minecraft.client.multiplayer.ClientLevel level, BlockPos camPos) {
		if (level.isOutsideBuildHeight(camPos)) {
			return true;
		}
		if (level.dimensionType().hasCeiling() || !level.dimensionType().hasSkyLight()) {
			// In Nether/End/ceiling dimensions, treat open spaces (> 6 blocks clear overhead) as outdoors.
			for (int dy = 1; dy <= 6; dy++) {
				BlockState above = level.getBlockState(camPos.above(dy));
				if (!above.isAir() && above.canOcclude()) {
					return false;
				}
			}
			return true;
		}
		return level.canSeeSky(camPos) || level.canSeeSky(camPos.above(2));
	}

	/**
	 * Filters collected sections using pre-allocated primitive bitwise BFS traversal,
	 * hysteresis cache reuse, and portal-aware below-feet culling in {@code MAIN_VIEW}.
	 */
	public void filterVisibleSections(
		Frustum frustum,
		List<SectionRenderDispatcher.RenderSection> visibleSections,
		List<SectionRenderDispatcher.RenderSection> nearbySections
	) {
		if (!cameraUpdated || visibleSections == null || visibleSections.size() <= 1) {
			return;
		}
		if (!Double.isFinite(cameraX) || !Double.isFinite(cameraY) || !Double.isFinite(cameraZ)) {
			return;
		}
		// Strict MAIN_VIEW / SHADOW_VIEW isolation: shadow passes bypass and never mutate MAIN_VIEW cache.
		if (VisibilityContextTracker.getMode() == VisibilityContextMode.SHADOW_VIEW
			|| VisibilityContextTracker.shouldBypassEnvelope()) {
			return;
		}

		try {
			if (frustum != null) {
				BlockEntityCuller.getInstance().updateFrustum(frustum);
			}
			Minecraft mc = Minecraft.getInstance();
			ViewArea viewArea = (mc != null && mc.levelRenderer != null) ? mc.levelRenderer.viewArea() : null;
			int candidateCount = visibleSections.size();
			lastCandidateCount = candidateCount;
			ButterDiagnostics diagnostics = ButterDiagnostics.getInstance();
			diagnostics.recordSectionsVisited(candidateCount);

			ButterConfig config = ButterConfigManager.get();
			boolean bitwiseEnabled = BitwiseVisibilityMask.isEnabled();
			boolean checkPortals = config.visibility.openingPortalExpansion;
			boolean hysteresisEnabled = config.visibility.dynamicFrustumHysteresis;

			Object inFirst = visibleSections.get(0);
			Object inMid = visibleSections.get(candidateCount >>> 1);
			Object inLast = visibleSections.get(candidateCount - 1);

			boolean cameraSteady = !hysteresis.hasCameraMovedBeyondThreshold(
				cameraX, cameraY, cameraZ, cameraYaw, cameraPitch, hysteresisEnabled
			);

			// Outdoors: drop sections buried below the surface (caves, ores, tunnels). The list is
			// rebuilt by vanilla on every call, so this runs every time; the cache below is skipped.
			if (cameraOutdoors && SurfaceCaveCuller.isEnabled(config) && mc != null && mc.level != null) {
				int buried = SurfaceCaveCuller.getInstance().cull(mc.level, visibleSections, nearbySections, cameraSectionNode);
				if (buried > 0) {
					diagnostics.recordSectionsCulledByVisGraph(buried);
					diagnostics.recordSectionsCulledBelowFeet(buried);
				}
				lastAcceptedCount = visibleSections.size();
				cachedVisibilityValid = false;
				return;
			}

			// Outdoors, async SectionOcclusionGraph already consumes DirectionalVisGraph bitmasks;
			// reuse cached steady-state confirmation without re-running render-thread BFS.
			if (cameraOutdoors) {
				if (cachedVisibilityValid
					&& cachedOutdoors
					&& cameraSteady
					&& cameraSectionNode == cachedCameraSectionNode
					&& Math.abs(candidateCount - cachedInputCount) <= 4) {
					lastAcceptedCount = candidateCount;
					diagnostics.recordVisibilityCacheHit();
					return;
				}
				cachedInputCount = candidateCount;
				cachedInputFirst = inFirst;
				cachedInputMid = inMid;
				cachedInputLast = inLast;
				cachedOutputCount = candidateCount;
				cachedOutputFirst = inFirst;
				cachedOutputMid = inMid;
				cachedOutputLast = inLast;
				cachedCameraSectionNode = cameraSectionNode;
				cachedOutdoors = true;
				cachedVisibilityValid = true;
				hysteresis.markVisibilityCacheSynced(cameraX, cameraY, cameraZ, cameraYaw, cameraPitch);
				lastAcceptedCount = candidateCount;
				return;
			}

			LearnedRuntimeAdjustments learned = WorldPatternLearner.getInstance().getActiveAdjustments();
			double belowRange = learned.resolveBelowCameraRange(config.visibility.belowCameraRangeBlocks);
			double aboveRange = learned.resolveAboveCameraRange(config.visibility.aboveCameraRangeBlocks);

			double motionSlack = hysteresisEnabled ? hysteresis.getDynamicMarginDegrees() * 0.8 : 0.0;
			double lookDownBonus = cameraPitch > 12.0f ? (cameraPitch - 12.0) * 1.5 : 0.0;
			double lookUpBonus = cameraPitch < -12.0f ? (-cameraPitch - 12.0) * 1.5 : 0.0;

			double minAllowedY = cameraY - belowRange - motionSlack - lookDownBonus;
			double maxAllowedY = cameraY + aboveRange + motionSlack + lookUpBonus;

			long minYBits = Double.doubleToRawLongBits(minAllowedY);
			long maxYBits = Double.doubleToRawLongBits(maxAllowedY);
			TerrainRenderRegionManager regionManager = TerrainRenderRegionManager.getInstance();

			boolean sameContext = cachedVisibilityValid
				&& cameraSteady
				&& cameraSectionNode == cachedCameraSectionNode
				&& cameraOutdoors == cachedOutdoors
				&& bitwiseEnabled == cachedBitwise
				&& checkPortals == cachedCheckPortals
				&& minYBits == cachedMinYBits
				&& maxYBits == cachedMaxYBits;

			if (sameContext
				&& candidateCount == cachedOutputCount
				&& inFirst == cachedOutputFirst
				&& inMid == cachedOutputMid
				&& inLast == cachedOutputLast) {
				lastAcceptedCount = candidateCount;
				diagnostics.recordVisibilityCacheHit();
				return;
			}

			if (sameContext
				&& candidateCount == cachedInputCount
				&& !cachedAccepted.isEmpty()
				&& inFirst == cachedInputFirst
				&& inMid == cachedInputMid
				&& inLast == cachedInputLast) {
				visibleSections.clear();
				visibleSections.addAll(cachedAccepted);
				if (nearbySections != null && !nearbySections.isEmpty()) {
					compactNearbyFromCachedSet(nearbySections);
				}
				int acceptedCount = cachedAccepted.size();
				lastAcceptedCount = acceptedCount;
				diagnostics.recordSectionsCulledByVisGraph(candidateCount - acceptedCount);
				diagnostics.recordVisibilityCacheHit();
				return;
			}

			portalDetector.beginFrame();
			ensureCandidateScratchCapacity(candidateCount);
			accepted.clear();

			int culledBelowFeet = 0;

			if (bitwiseEnabled) {
				if (cameraSectionNode == bfsOverflowSectionNode) {
					portalDetector.endFrame();
					lastAcceptedCount = candidateCount;
					cachedVisibilityValid = false;
					return;
				}
				culledBelowFeet = runPrimitiveBitwiseBfs(
					frustum,
					viewArea,
					regionManager,
					visibleSections,
					candidateCount,
					minAllowedY,
					maxAllowedY,
					checkPortals,
					!cameraOutdoors
				);
				if (culledBelowFeet < 0) {
					// Too much open space to walk (a cave open to the sky): keep vanilla's list unchanged.
					bfsOverflowSectionNode = cameraSectionNode;
					if (!bfsOverflowLogged) {
						bfsOverflowLogged = true;
						ButterClientMod.LOGGER.info("[Butter] Visibility filter skipped here: too much open space ({} candidates).", candidateCount);
					}
					accepted.clear();
					nodeToCandidateIdx.clear();
					visitedAirEntryMask.clear();
					portalDetector.endFrame();
					lastAcceptedCount = candidateCount;
					cachedVisibilityValid = false;
					return;
				}
				bfsOverflowSectionNode = Long.MIN_VALUE;
			} else if (!cameraOutdoors) {
				long lastRegKey = Long.MIN_VALUE;
				RenderRegion lastReg = null;
				for (int i = 0; i < candidateCount; i++) {
					SectionRenderDispatcher.RenderSection section = visibleSections.get(i);
					if (section == null) {
						continue;
					}
					long node = section.getSectionNode();
					long regKey = RenderRegion.regionKeyForSection(node);
					if (regKey != lastRegKey) {
						lastRegKey = regKey;
						lastReg = regionManager.getRegionIfPresent(regKey);
					}
					int localIdx = RenderRegion.localIndex(node);
					long mask = resolveSectionBitmask(section, lastReg, localIdx);
					boolean hasNonSolid = lastReg != null && (lastReg.layerFlags[localIdx] & NON_SOLID_LAYER_MASK) != 0;
					if (isSectionWithinEnvelope(section, node, mask, hasNonSolid, minAllowedY, maxAllowedY, checkPortals)) {
						acceptedFlags[i] = true;
						accepted.add(section);
					} else if (SectionPos.sectionToBlockCoord(SectionPos.y(node)) + 15 < minAllowedY) {
						culledBelowFeet++;
					}
				}
			} else {
				portalDetector.endFrame();
				lastAcceptedCount = candidateCount;
				cachedVisibilityValid = false;
				return;
			}

			if (!accepted.isEmpty()) {
				int acceptedCount = accepted.size();
				if (acceptedCount < candidateCount) {
					visibleSections.clear();
					visibleSections.addAll(accepted);
					if (nearbySections != null && !nearbySections.isEmpty()) {
						compactNearbyFromFlags(nearbySections);
					}
				}
				lastAcceptedCount = acceptedCount;
				int culledTotal = candidateCount - acceptedCount;
				diagnostics.recordSectionsCulledByVisGraph(culledTotal);
				if (culledBelowFeet > 0) {
					diagnostics.recordSectionsCulledBelowFeet(culledBelowFeet);
				}

				cachedAccepted.clear();
				cachedAccepted.addAll(accepted);
				cachedAcceptedNodes.clear();
				cachedAcceptedNodes.ensureCapacity(acceptedCount * 2);
				for (int i = 0; i < acceptedCount; i++) {
					cachedAcceptedNodes.add(accepted.get(i).getSectionNode());
				}
				cachedInputCount = candidateCount;
				cachedInputFirst = inFirst;
				cachedInputMid = inMid;
				cachedInputLast = inLast;
				cachedOutputCount = acceptedCount;
				cachedOutputFirst = accepted.get(0);
				cachedOutputMid = accepted.get(acceptedCount >>> 1);
				cachedOutputLast = accepted.get(acceptedCount - 1);
				cachedCameraSectionNode = cameraSectionNode;
				cachedOutdoors = cameraOutdoors;
				cachedBitwise = bitwiseEnabled;
				cachedCheckPortals = checkPortals;
				cachedMinYBits = minYBits;
				cachedMaxYBits = maxYBits;
				cachedVisibilityValid = true;
				hysteresis.markVisibilityCacheSynced(cameraX, cameraY, cameraZ, cameraYaw, cameraPitch);
			} else {
				lastAcceptedCount = candidateCount;
				cachedVisibilityValid = false;
				cachedAcceptedNodes.clear();
				hysteresis.resetSync();
			}

			accepted.clear();
			nodeToCandidateIdx.clear();
			visitedAirEntryMask.clear();
			portalDetector.endFrame();
		} catch (Throwable t) {
			accepted.clear();
			nodeToCandidateIdx.clear();
			visitedAirEntryMask.clear();
			cachedVisibilityValid = false;
			ButterDiagnostics.getInstance().recordFallback();
			ButterClientMod.LOGGER.warn("[Butter] View-driven visibility fallback triggered due to error.", t);
		}
	}

	private int runPrimitiveBitwiseBfs(
		Frustum frustum,
		ViewArea viewArea,
		TerrainRenderRegionManager regionManager,
		List<SectionRenderDispatcher.RenderSection> visibleSections,
		int candidateCount,
		double minAllowedY,
		double maxAllowedY,
		boolean checkPortals,
		boolean enforceVerticalEnvelope
	) {
		nodeToCandidateIdx.clear();
		nodeToCandidateIdx.ensureCapacity(candidateCount * 2);
		visitedAirEntryMask.clear();
		visitedAirEntryMask.ensureCapacity(Math.max(1024, candidateCount));

		long lastRegKey = Long.MIN_VALUE;
		RenderRegion lastReg = null;

		for (int i = 0; i < candidateCount; i++) {
			SectionRenderDispatcher.RenderSection sec = visibleSections.get(i);
			if (sec == null) {
				acceptedFlags[i] = false;
				visitedEntryMasks[i] = 0;
				sectionVisMasks[i] = BitwiseVisibilityMask.ALL_VISIBLE_MASK;
				portalOrOpenFlags[i] = true;
				continue;
			}
			long node = sec.getSectionNode();
			nodeToCandidateIdx.put(node, i);
			acceptedFlags[i] = false;
			visitedEntryMasks[i] = 0;

			long regKey = RenderRegion.regionKeyForSection(node);
			if (regKey != lastRegKey) {
				lastRegKey = regKey;
				lastReg = regionManager.getRegionIfPresent(regKey);
			}
			int localIdx = RenderRegion.localIndex(node);
			long mask = resolveSectionBitmask(sec, lastReg, localIdx);
			sectionVisMasks[i] = mask;

			SectionMesh mesh = sec.getSectionMesh();
			boolean isEmptyOrUncompiled = mesh == null
				|| mesh == CompiledSectionMesh.UNCOMPILED
				|| !mesh.hasRenderableLayers();
			boolean hasNonSolid = lastReg != null && (lastReg.layerFlags[localIdx] & NON_SOLID_LAYER_MASK) != 0;
			int secMinY = SectionPos.sectionToBlockCoord(SectionPos.y(node));
			portalOrOpenFlags[i] = portalDetector.hasDownwardOrTransparentOpening(
				node,
				mask,
				secMinY,
				cameraY,
				isEmptyOrUncompiled,
				hasNonSolid
			);
		}

		int camSecX = SectionPos.x(cameraSectionNode);
		int camSecY = SectionPos.y(cameraSectionNode);
		int camSecZ = SectionPos.z(cameraSectionNode);

		int queueCap = bfsQueueNodes.length;
		int queueMask = queueCap - 1;
		int qHead = 0;
		int qTail = 0;
		int qCount = 0;

		// Always seed cameraSectionNode (even when camera stands inside an empty air section).
		int camIdx = nodeToCandidateIdx.get(cameraSectionNode);
		if (camIdx >= 0) {
			acceptedFlags[camIdx] = true;
			visitedEntryMasks[camIdx] = (byte) BitwiseVisibilityMask.ALL_FACES_6BIT;
			accepted.add(visibleSections.get(camIdx));
			bfsQueueNodes[qTail] = cameraSectionNode;
			bfsQueueCandidateIdx[qTail] = camIdx;
			bfsQueueEntryDir[qTail] = (byte) -1;
			qTail = (qTail + 1) & queueMask;
			qCount++;
		} else {
			visitedAirEntryMask.put(cameraSectionNode, (byte) BitwiseVisibilityMask.ALL_FACES_6BIT);
			bfsQueueNodes[qTail] = cameraSectionNode;
			bfsQueueCandidateIdx[qTail] = -1;
			bfsQueueEntryDir[qTail] = (byte) -1;
			qTail = (qTail + 1) & queueMask;
			qCount++;
		}

		// Seed near-camera sections and UNCOMPILED sections so meshing never stalls.
		for (int i = 0; i < candidateCount; i++) {
			if (acceptedFlags[i]) {
				continue;
			}
			SectionRenderDispatcher.RenderSection sec = visibleSections.get(i);
			if (sec == null) {
				continue;
			}
			long node = sec.getSectionNode();
			boolean uncompiled = sec.getSectionMesh() == CompiledSectionMesh.UNCOMPILED;
			if (isWithinNearSphere(node) || uncompiled) {
				acceptedFlags[i] = true;
				visitedEntryMasks[i] = (byte) BitwiseVisibilityMask.ALL_FACES_6BIT;
				accepted.add(sec);
				if (qCount == queueCap) {
					growCircularQueue(qHead, qCount);
					queueCap = bfsQueueNodes.length;
					queueMask = queueCap - 1;
					qHead = 0;
					qTail = qCount;
				}
				bfsQueueNodes[qTail] = node;
				bfsQueueCandidateIdx[qTail] = i;
				bfsQueueEntryDir[qTail] = (byte) -1;
				qTail = (qTail + 1) & queueMask;
				qCount++;
			}
		}

		final ViewAreaAccessor viewAreaAccess = (viewArea instanceof ViewAreaAccessor va) ? va : null;
		final FrustumAccessor frustumAccess = (frustum instanceof FrustumAccessor fa) ? fa : null;

		// Each section can be entered from 6 sides; past this much work the walk costs more than it saves.
		int workBudget = Math.max(40_000, candidateCount * 8);
		int work = 0;
		while (qCount > 0) {
			if (++work > workBudget) {
				return -1;
			}
			long node = bfsQueueNodes[qHead];
			int curIdx = bfsQueueCandidateIdx[qHead];
			int entryDir = bfsQueueEntryDir[qHead];
			qHead = (qHead + 1) & queueMask;
			qCount--;

			long visMask = (curIdx >= 0) ? sectionVisMasks[curIdx] : BitwiseVisibilityMask.ALL_VISIBLE_MASK;
			int exitMask = entryDir < 0
				? BitwiseVisibilityMask.ALL_FACES_6BIT
				: BitwiseVisibilityMask.exitFacesFrom(visMask, entryDir);
			if (exitMask == 0) {
				continue;
			}

			int outwardMask = DirectionalVisGraph.outwardDirectionMask(
				SectionPos.x(node),
				SectionPos.y(node),
				SectionPos.z(node),
				camSecX,
				camSecY,
				camSecZ
			);
			exitMask &= outwardMask;

			for (int dirOrd = 0; dirOrd < ALL_DIRS.length; dirOrd++) {
				if ((exitMask & (1 << dirOrd)) == 0) {
					continue;
				}
				long nextNode = SectionPos.offset(node, ALL_DIRS[dirOrd]);
				int nextIdx = nodeToCandidateIdx.get(nextNode);
				int enterOrd = OPPOSITE_ORDINAL[dirOrd];
				int enterBit = 1 << enterOrd;

				if (nextIdx >= 0) {
					if (enforceVerticalEnvelope) {
						int nextMinY = SectionPos.sectionToBlockCoord(SectionPos.y(nextNode));
						int nextMaxY = nextMinY + 15;
						boolean withinVertical = (nextMaxY >= minAllowedY && nextMinY <= maxAllowedY)
							|| isWithinNearSphere(nextNode)
							|| (checkPortals && portalOrOpenFlags[nextIdx]);
						if (!withinVertical) {
							continue;
						}
					}

					byte prevBits = visitedEntryMasks[nextIdx];
					if ((prevBits & enterBit) == 0) {
						visitedEntryMasks[nextIdx] = (byte) (prevBits | enterBit);
						if (!acceptedFlags[nextIdx]) {
							acceptedFlags[nextIdx] = true;
							accepted.add(visibleSections.get(nextIdx));
						}
						if (qCount == queueCap) {
							growCircularQueue(qHead, qCount);
							queueCap = bfsQueueNodes.length;
							queueMask = queueCap - 1;
							qHead = 0;
							qTail = qCount;
						}
						bfsQueueNodes[qTail] = nextNode;
						bfsQueueCandidateIdx[qTail] = nextIdx;
						bfsQueueEntryDir[qTail] = (byte) enterOrd;
						qTail = (qTail + 1) & queueMask;
						qCount++;
					}
				} else if (viewAreaAccess != null && frustumAccess != null) {
					// Bridge seamlessly across empty air sections inside the frustum.
					SectionRenderDispatcher.RenderSection airSec = viewAreaAccess.butter$getRenderSection(nextNode);
					if (airSec == null) {
						continue;
					}
					SectionMesh airMesh = airSec.getSectionMesh();
					if (airMesh != null && airMesh != CompiledSectionMesh.UNCOMPILED && airMesh.hasRenderableLayers()) {
						continue;
					}
					// Empty air only carries the walk inside the height envelope: open sky above a cave
					// would otherwise add tens of thousands of sections to walk every frame.
					if (enforceVerticalEnvelope) {
						int nextMinY = SectionPos.sectionToBlockCoord(SectionPos.y(nextNode));
						int nextMaxY = nextMinY + 15;
						if (!(nextMaxY >= minAllowedY && nextMinY <= maxAllowedY)
							&& !isWithinNearSphere(nextNode)) {
							continue;
						}
					}
					byte prevAir = visitedAirEntryMask.get(nextNode);
					// Air is see-through from every side: a second entry adds no exit the outward rule allows.
					if (prevAir != 0) {
						continue;
					}
					double minX = SectionPos.sectionToBlockCoord(SectionPos.x(nextNode)) - 8.0;
					double minY = SectionPos.sectionToBlockCoord(SectionPos.y(nextNode)) - 8.0;
					double minZ = SectionPos.sectionToBlockCoord(SectionPos.z(nextNode)) - 8.0;
					int res = frustumAccess.butter$cubeInFrustum(
						minX, minY, minZ, minX + 32.0, minY + 32.0, minZ + 32.0
					);
					if (res != -2 && res != -1) {
						continue;
					}

					visitedAirEntryMask.put(nextNode, (byte) (prevAir | enterBit));
					if (qCount == queueCap) {
						growCircularQueue(qHead, qCount);
						queueCap = bfsQueueNodes.length;
						queueMask = queueCap - 1;
						qHead = 0;
						qTail = qCount;
					}
					bfsQueueNodes[qTail] = nextNode;
					bfsQueueCandidateIdx[qTail] = -1;
					bfsQueueEntryDir[qTail] = (byte) enterOrd;
					qTail = (qTail + 1) & queueMask;
					qCount++;
				}
			}
		}

		// Count occluded sections below the feet envelope once cleanly.
		int culledBelowFeet = 0;
		if (enforceVerticalEnvelope) {
			for (int i = 0; i < candidateCount; i++) {
				if (acceptedFlags[i]) {
					continue;
				}
				SectionRenderDispatcher.RenderSection sec = visibleSections.get(i);
				if (sec == null) {
					continue;
				}
				int secMaxY = SectionPos.sectionToBlockCoord(SectionPos.y(sec.getSectionNode())) + 15;
				if (secMaxY < minAllowedY) {
					culledBelowFeet++;
				}
			}
		}

		return culledBelowFeet;
	}

	private static long resolveSectionBitmask(
		SectionRenderDispatcher.RenderSection section,
		RenderRegion region,
		int localIdx
	) {
		SectionMesh mesh = section.getSectionMesh();
		if (mesh == null || mesh == CompiledSectionMesh.UNCOMPILED || !mesh.hasRenderableLayers()) {
			return BitwiseVisibilityMask.ALL_VISIBLE_MASK;
		}
		if (region != null) {
			return region.getVisibilityBitmask(localIdx);
		}
		return BitwiseVisibilityMask.fromSectionMesh(mesh);
	}

	private void ensureCandidateScratchCapacity(int candidateCount) {
		if (candidateCount > acceptedFlags.length) {
			int cap = Integer.highestOneBit(Math.max(candidateCount, 256) - 1) << 1;
			acceptedFlags = new boolean[cap];
			visitedEntryMasks = new byte[cap];
			sectionVisMasks = new long[cap];
			portalOrOpenFlags = new boolean[cap];
		}
		int minQueueCap = Integer.highestOneBit(Math.max(candidateCount * 2, 256) - 1) << 1;
		if (bfsQueueNodes.length < minQueueCap) {
			bfsQueueNodes = new long[minQueueCap];
			bfsQueueCandidateIdx = new int[minQueueCap];
			bfsQueueEntryDir = new byte[minQueueCap];
		}
	}

	private void growCircularQueue(int head, int count) {
		int oldCap = bfsQueueNodes.length;
		int newCap = oldCap << 1;
		long[] nextNodes = new long[newCap];
		int[] nextIdx = new int[newCap];
		byte[] nextDir = new byte[newCap];
		int firstPart = oldCap - head;
		if (count <= firstPart) {
			System.arraycopy(bfsQueueNodes, head, nextNodes, 0, count);
			System.arraycopy(bfsQueueCandidateIdx, head, nextIdx, 0, count);
			System.arraycopy(bfsQueueEntryDir, head, nextDir, 0, count);
		} else {
			System.arraycopy(bfsQueueNodes, head, nextNodes, 0, firstPart);
			System.arraycopy(bfsQueueCandidateIdx, head, nextIdx, 0, firstPart);
			System.arraycopy(bfsQueueEntryDir, head, nextDir, 0, firstPart);
			int rem = count - firstPart;
			System.arraycopy(bfsQueueNodes, 0, nextNodes, firstPart, rem);
			System.arraycopy(bfsQueueCandidateIdx, 0, nextIdx, firstPart, rem);
			System.arraycopy(bfsQueueEntryDir, 0, nextDir, firstPart, rem);
		}
		bfsQueueNodes = nextNodes;
		bfsQueueCandidateIdx = nextIdx;
		bfsQueueEntryDir = nextDir;
	}

	private void compactNearbyFromFlags(List<SectionRenderDispatcher.RenderSection> nearbySections) {
		int write = 0;
		int nearSize = nearbySections.size();
		for (int i = 0; i < nearSize; i++) {
			SectionRenderDispatcher.RenderSection near = nearbySections.get(i);
			if (near == null) {
				continue;
			}
			int idx = nodeToCandidateIdx.get(near.getSectionNode());
			if (idx >= 0 && acceptedFlags[idx]) {
				nearbySections.set(write++, near);
			}
		}
		while (nearbySections.size() > write) {
			nearbySections.remove(nearbySections.size() - 1);
		}
	}

	private void compactNearbyFromCachedSet(List<SectionRenderDispatcher.RenderSection> nearbySections) {
		int write = 0;
		int nearSize = nearbySections.size();
		for (int i = 0; i < nearSize; i++) {
			SectionRenderDispatcher.RenderSection near = nearbySections.get(i);
			if (near != null && cachedAcceptedNodes.contains(near.getSectionNode())) {
				nearbySections.set(write++, near);
			}
		}
		while (nearbySections.size() > write) {
			nearbySections.remove(nearbySections.size() - 1);
		}
	}

	private boolean isWithinNearSphere(long node) {
		double centerX = SectionPos.sectionToBlockCoord(SectionPos.x(node)) + 8.0;
		double centerY = SectionPos.sectionToBlockCoord(SectionPos.y(node)) + 8.0;
		double centerZ = SectionPos.sectionToBlockCoord(SectionPos.z(node)) + 8.0;
		double dx = centerX - cameraX;
		double dy = centerY - cameraY;
		double dz = centerZ - cameraZ;
		return (dx * dx + dy * dy + dz * dz) <= 32.0 * 32.0;
	}

	private boolean isSectionWithinEnvelope(
		SectionRenderDispatcher.RenderSection section,
		long node,
		long visMask,
		boolean hasNonSolid,
		double minAllowedY,
		double maxAllowedY,
		boolean checkPortals
	) {
		int secMinY = SectionPos.sectionToBlockCoord(SectionPos.y(node));
		int secMaxY = secMinY + 15;
		if (secMaxY >= minAllowedY && secMinY <= maxAllowedY) {
			return true;
		}
		if (isWithinNearSphere(node)) {
			return true;
		}
		if (!checkPortals) {
			return false;
		}
		SectionMesh mesh = section.getSectionMesh();
		boolean isEmptyOrUncompiled = mesh == null
			|| mesh == CompiledSectionMesh.UNCOMPILED
			|| !mesh.hasRenderableLayers();
		return portalDetector.hasDownwardOrTransparentOpening(
			node,
			visMask,
			secMinY,
			cameraY,
			isEmptyOrUncompiled,
			hasNonSolid
		);
	}

	/**
	 * Computes a view-weighted priority score for chunk meshing tasks (lower score = polled first).
	 */
	public double scoreSectionTask(BlockPos renderOrigin, Vec3 cameraPos) {
		double cx = renderOrigin.getX() + 8.0;
		double cy = renderOrigin.getY() + 8.0;
		double cz = renderOrigin.getZ() + 8.0;
		double distSq = renderOrigin.distToCenterSqr(cameraPos);
		if (!cameraUpdated) {
			return distSq;
		}
		double alignment = hysteresis.alignmentScore(cameraPos.x, cameraPos.y, cameraPos.z, cx, cy, cz);
		double weight;
		if (alignment >= 0.7) {
			weight = 0.35;
		} else if (alignment >= 0.0) {
			weight = 0.45 + (1.0 - alignment) * 1.15;
		} else {
			weight = 2.4;
		}
		return distSq * weight;
	}

	public CameraMotionHysteresis getHysteresis() {
		return hysteresis;
	}

	public PortalOpeningDetector getPortalDetector() {
		return portalDetector;
	}

	public int getLastCandidateCount() {
		return lastCandidateCount;
	}

	public int getLastAcceptedCount() {
		return lastAcceptedCount;
	}

	public boolean isCameraOutdoors() {
		return cameraOutdoors;
	}

	/**
	 * O(1) visibility check for entities, block entities, and particles.
	 * Returns {@code true} conservatively outdoors, within the near sphere (32 blocks),
	 * or when cached visibility is not yet valid.
	 */
	public boolean isSectionVisibleOrNear(long sectionNode) {
		if (!cameraUpdated || cameraOutdoors || !cachedVisibilityValid) {
			return true;
		}
		if (isWithinNearSphere(sectionNode)) {
			return true;
		}
		return cachedAcceptedNodes.contains(sectionNode);
	}

	public void recordPostFilterEndpoints(List<SectionRenderDispatcher.RenderSection> sections) {
		if (!cachedVisibilityValid || sections == null || sections.isEmpty()) {
			return;
		}
		int n = sections.size();
		if (n <= cachedAccepted.size()) {
			cachedOutputCount = n;
			cachedOutputFirst = sections.get(0);
			cachedOutputMid = sections.get(n >>> 1);
			cachedOutputLast = sections.get(n - 1);
		}
	}

	public void reset() {
		cameraUpdated = false;
		SurfaceCaveCuller.getInstance().reset();
		cameraOutdoors = true;
		lastOutdoorsLevel = null;
		lastOutdoorsBlockX = Integer.MIN_VALUE;
		lastOutdoorsBlockY = Integer.MIN_VALUE;
		lastOutdoorsBlockZ = Integer.MIN_VALUE;
		cameraYaw = 0.0f;
		cameraPitch = 0.0f;
		lastCandidateCount = 0;
		lastAcceptedCount = 0;
		nodeToCandidateIdx.clear();
		visitedAirEntryMask.clear();
		Arrays.fill(acceptedFlags, false);
		Arrays.fill(visitedEntryMasks, (byte) 0);
		accepted.clear();
		cachedAccepted.clear();
		cachedAcceptedNodes.clear();
		cachedVisibilityValid = false;
		cachedInputCount = -1;
		cachedInputFirst = null;
		cachedInputMid = null;
		cachedInputLast = null;
		cachedOutputCount = -1;
		cachedOutputFirst = null;
		cachedOutputMid = null;
		cachedOutputLast = null;
		cachedUploadEpoch = -1L;
		hysteresis.resetSync();
		portalDetector.beginFrame();
		portalDetector.endFrame();
	}
}
