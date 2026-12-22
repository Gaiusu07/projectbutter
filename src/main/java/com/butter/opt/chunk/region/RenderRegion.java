package com.butter.opt.chunk.region;

import com.butter.opt.chunk.mesh.QuadFacingSorter;
import com.butter.opt.chunk.buffer.RegionBufferPool;
import com.butter.opt.chunk.buffer.VulkanBufferArena;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.pipeline.IndexType;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.SectionPos;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Spatial Render Region grouping {@code 8 x 4 x 8 = 256} subchunk sections
 * ({@code 128 x 64 x 128} blocks) with flat primitive metadata arrays, per-region GPU
 * {@link VulkanBufferArena} backing, and zero-allocation render-thread scratch buffers.
 */
public final class RenderRegion {
	public static final int REGION_SHIFT_X = 3;
	public static final int REGION_SHIFT_Y = 2;
	public static final int REGION_SHIFT_Z = 3;

	public static final int REGION_WIDTH = 1 << REGION_SHIFT_X;  // 8
	public static final int REGION_HEIGHT = 1 << REGION_SHIFT_Y; // 4
	public static final int REGION_DEPTH = 1 << REGION_SHIFT_Z;  // 8
	public static final int REGION_VOLUME = REGION_WIDTH * REGION_HEIGHT * REGION_DEPTH; // 256
	public static final int LAYER_COUNT = ChunkSectionLayer.values().length; // 3

	public static final byte INDEX_MODE_SHARED_QUAD = 0;
	public static final byte INDEX_MODE_CUSTOM_SHORT = 1;
	public static final byte INDEX_MODE_CUSTOM_INT = 2;

	private final long regionKey;
	private final int regionX;
	private final int regionY;
	private final int regionZ;
	private final int minBlockX;
	private final int minBlockY;
	private final int minBlockZ;
	private final int maxBlockX;
	private final int maxBlockY;
	private final int maxBlockZ;
	private final double centerBlockX;
	private final double centerBlockY;
	private final double centerBlockZ;
	private final int vertexStrideBytes;
	/** Small number unique among live regions; indexes per-section data kept on the GPU. */
	public final int gpuSlot;

	// Contiguous flat section metadata (indexed 0..255 by localIndex(sectionNode))
	public final long[] sectionNodes = new long[REGION_VOLUME];
	public final int[] originX = new int[REGION_VOLUME];
	public final int[] originY = new int[REGION_VOLUME];
	public final int[] originZ = new int[REGION_VOLUME];
	public final byte[] layerFlags = new byte[REGION_VOLUME];
	/** Packed geometry box per section for occlusion tests (see SectionGeometryBounds); 0 = whole section. */
	public final long[] geometryBounds = new long[REGION_VOLUME];
	public final byte[] dirtyFlags = new byte[REGION_VOLUME];
	public final long[] visibilityMasks = new long[REGION_VOLUME];
	/** Animated sprites of each slot's section, looked up once per compile ({@link com.butter.opt.quality.SmartTextureAnimationController#entryFor}). */
	public final Object[] animSprites = new Object[REGION_VOLUME];

	public void setVisibilityBitmask(int localIdx, long mask) {
		if (localIdx >= 0 && localIdx < REGION_VOLUME) {
			this.visibilityMasks[localIdx] = mask;
		}
	}

	public long getVisibilityBitmask(int localIdx) {
		if (localIdx >= 0 && localIdx < REGION_VOLUME) {
			return this.visibilityMasks[localIdx];
		}
		return com.butter.opt.visibility.BitwiseVisibilityMask.ALL_VISIBLE_MASK;
	}

	// Contiguous flat draw metadata per (section * 3 + layerOrdinal)
	public final int[] baseVertex = new int[REGION_VOLUME * LAYER_COUNT];
	public final int[] vertexCount = new int[REGION_VOLUME * LAYER_COUNT];
	public final int[] firstIndex = new int[REGION_VOLUME * LAYER_COUNT];
	public final int[] indexCount = new int[REGION_VOLUME * LAYER_COUNT];
	public final byte[] indexMode = new byte[REGION_VOLUME * LAYER_COUNT];
	/** Per slot: quad count of each facing group (7 per slot), or all zero when the slot is ungrouped. */
	public final int[] facingQuads = new int[REGION_VOLUME * LAYER_COUNT * QuadFacingSorter.GROUP_COUNT];
	/** Per slot: per direction, the section-local face plane nearest to 'behind' (6 per slot). */
	public final float[] facingPlanes = new float[REGION_VOLUME * LAYER_COUNT * 6];
	public final boolean[] hasFacing = new boolean[REGION_VOLUME * LAYER_COUNT];
	/**
	 * The same facing data packed per slot for the per-frame draw pass, so one section reads one or two adjacent cache
	 * lines instead of three spread over two arrays: [0..6] quads per group, [7..12] planes as float bits, [13] bit mask of
	 * the non-empty groups. Valid only where {@link #hasFacing} is set.
	 */
	public static final int FACING_STRIDE = 24;
	/** Draw fields copied next to the facing data (same values as the arrays above), read by the per-frame pass. */
	public static final int REC_INDEX_COUNT = 14;
	public static final int REC_BASE_VERTEX = 15;
	public static final int REC_FIRST_INDEX = 16;
	public static final int REC_MODE = 17;
	public static final int REC_HAS_FACING = 18;
	/** {@link #saneEpoch} at which this slot passed the bounds check; 0 = not checked since it last changed. */
	public static final int REC_SANE_EPOCH = 19;
	/** Bumped when an arena or the shared quad index buffer changes size, so every slot is checked again. */
	public int saneEpoch = 1;
	public int saneVertexCap = -1;
	public int saneIndexCap = -1;
	public int saneSharedQuad = -1;
	public static final int FACING_PLANES_AT = 7;
	public static final int FACING_MASK_AT = 13;
	public final int[] facingPacked = new int[REGION_VOLUME * LAYER_COUNT * FACING_STRIDE];

	/** Bumped on every change of a slot's draw data (upload, removal, relocation, release); keys the command cache below. */
	public volatile int drawVersion;
	/** Range of every facing plane stored in this region (section-local, only grows); bounds where the camera can be
	 * without changing which facing groups are drawn. */
	public volatile float facingPlaneMin = 0f;
	public volatile float facingPlaneMax = 16f;
	public long visibleSetBuild = -1L;
	// Command cache per layer, owned by whichever thread builds this region's part of the list (TerrainRenderRegionManager).
	/** Four numbers per command: index count, first index, base vertex, and the section's local index. */
	public final int[][] cmdCache = new int[LAYER_COUNT][];
	public final int[] cmdCacheCount = new int[LAYER_COUNT];
	public final int[][] batchCache = new int[LAYER_COUNT][];
	public final int[] batchCacheCount = new int[LAYER_COUNT];
	public final long[][] statCache = new long[LAYER_COUNT][5];
	public final int[] cacheDrawVersion = new int[LAYER_COUNT];
	public final int[] cacheSaneEpoch = new int[LAYER_COUNT];
	public final long[] cacheCamKey = new long[LAYER_COUNT];
	public final byte[] cacheFlags = new byte[LAYER_COUNT];
	public final long[] cacheBuild = new long[LAYER_COUNT];
	public final int[] prevVisible = new int[REGION_VOLUME];
	public int prevVisibleCount = -1;
	public long visibleCheckedBuild = -1L;
	public boolean visibleSame;
	/** This list's commands per layer, where they start in the whole list, and how many layers came from the cache or not. */
	public final int[] frameCmds = new int[LAYER_COUNT];
	public final int[] frameCmdStart = new int[LAYER_COUNT];
	public int frameLayersKept;
	public int frameLayersBuilt;

	private final VulkanBufferArena.Segment[] vertexSegments = new VulkanBufferArena.Segment[REGION_VOLUME * LAYER_COUNT];
	private final VulkanBufferArena.Segment[] indexSegments = new VulkanBufferArena.Segment[REGION_VOLUME * LAYER_COUNT];
	private final int[] layerCounts = new int[LAYER_COUNT];

	// Pre-allocated render-thread frame scratch arrays (never allocated during draw prep)
	public final int[] visibleLocalIndices = new int[REGION_VOLUME];
	public final int[] visibleInfoIndices = new int[REGION_VOLUME];
	public int visibleCount = 0;

	private VulkanBufferArena vertexArena;
	private VulkanBufferArena customIndexArena;

	public RenderRegion(long regionKey, int gpuSlot) {
		this.regionKey = regionKey;
		this.gpuSlot = gpuSlot;
		this.regionX = SectionPos.x(regionKey);
		this.regionY = SectionPos.y(regionKey);
		this.regionZ = SectionPos.z(regionKey);
		this.minBlockX = this.regionX * REGION_WIDTH * 16;
		this.minBlockY = this.regionY * REGION_HEIGHT * 16;
		this.minBlockZ = this.regionZ * REGION_DEPTH * 16;
		this.maxBlockX = this.minBlockX + REGION_WIDTH * 16;
		this.maxBlockY = this.minBlockY + REGION_HEIGHT * 16;
		this.maxBlockZ = this.minBlockZ + REGION_DEPTH * 16;
		this.centerBlockX = this.minBlockX + (REGION_WIDTH * 8.0);
		this.centerBlockY = this.minBlockY + (REGION_HEIGHT * 8.0);
		this.centerBlockZ = this.minBlockZ + (REGION_DEPTH * 8.0);
		// Fixed for the region's life: a change of vertex layout releases every region first.
		this.vertexStrideBytes = com.butter.opt.chunk.vertex.CompactTerrainCodec.regionStride();
		Arrays.fill(this.visibleInfoIndices, -1);
		Arrays.fill(this.visibilityMasks, com.butter.opt.visibility.BitwiseVisibilityMask.ALL_VISIBLE_MASK);
	}

	public static long regionKeyForSection(long sectionNode) {
		return SectionPos.asLong(
			SectionPos.x(sectionNode) >> REGION_SHIFT_X,
			SectionPos.y(sectionNode) >> REGION_SHIFT_Y,
			SectionPos.z(sectionNode) >> REGION_SHIFT_Z
		);
	}

	public static int localIndex(long sectionNode) {
		int lx = SectionPos.x(sectionNode) & (REGION_WIDTH - 1);
		int ly = SectionPos.y(sectionNode) & (REGION_HEIGHT - 1);
		int lz = SectionPos.z(sectionNode) & (REGION_DEPTH - 1);
		return (ly << (REGION_SHIFT_X + REGION_SHIFT_Z)) | (lz << REGION_SHIFT_X) | lx;
	}

	public synchronized void uploadSectionLayer(
		CommandEncoder encoder,
		long sectionNode,
		ChunkSectionLayer layer,
		ByteBuffer vertexPayload,
		ByteBuffer indexPayload,
		int drawIndexCount,
		boolean hasCustomIndexBuffer,
		IndexType customIndexType,
		byte compiledLayerMask,
		QuadFacingSorter.Groups facing
	) {
		if (layer == null) {
			return;
		}
		int localIdx = localIndex(sectionNode);
		int layerIdx = layer.ordinal();
		int slot = localIdx * LAYER_COUNT + layerIdx;

		this.sectionNodes[localIdx] = sectionNode;
		this.originX[localIdx] = SectionPos.sectionToBlockCoord(SectionPos.x(sectionNode));
		this.originY[localIdx] = SectionPos.sectionToBlockCoord(SectionPos.y(sectionNode));
		this.originZ[localIdx] = SectionPos.sectionToBlockCoord(SectionPos.z(sectionNode));

		if (vertexPayload != null) {
			this.animSprites[localIdx] = com.butter.opt.quality.SmartTextureAnimationController.getInstance().entryFor(sectionNode);
		}
		if (vertexPayload != null) {
			// Fresh section compilation: clear any sibling layers no longer present in CompiledSectionMesh.
			for (int otherIdx = 0; otherIdx < LAYER_COUNT; otherIdx++) {
				if (otherIdx != layerIdx && (compiledLayerMask & (1 << otherIdx)) == 0) {
					clearSectionLayerSlotLocked(localIdx, otherIdx);
				}
			}

			VulkanBufferArena vArena = getOrCreateVertexArenaLocked();
			VulkanBufferArena.Segment oldVSeg = vertexSegments[slot];
			if (oldVSeg != null) {
				vArena.free(oldVSeg);
				vertexSegments[slot] = null;
			}

			int vBytes = vertexPayload.remaining();
			VulkanBufferArena.Segment newVSeg = vArena.allocateAndUpload(encoder, vertexPayload);
			if (newVSeg == null) {
				clearSectionLayerSlotLocked(localIdx, layerIdx);
				return;
			}
			vertexSegments[slot] = newVSeg;
			baseVertex[slot] = newVSeg.offset() / vertexStrideBytes;
			vertexCount[slot] = vBytes / vertexStrideBytes;
			setFacingLocked(slot, facing, vertexCount[slot], hasCustomIndexBuffer);
			dirtyFlags[localIdx] |= (byte) (1 << layerIdx);
		} else if (vertexSegments[slot] == null) {
			// Translucent index resort arrived before vertex data was staged for this section; ignore cleanly.
			return;
		}

		if (hasCustomIndexBuffer && indexPayload != null && indexPayload.remaining() > 0 && customIndexType != null) {
			long maxIdx = maxIndex(indexPayload, customIndexType);
			if (maxIdx >= vertexCount[slot] && vertexPayload == null) {
				// A sort of the mesh before this one, arriving late: the order this mesh came with stays.
				return;
			}
			if (maxIdx >= vertexCount[slot]) {
				// Indices past the section's vertices: drawing them reads outside the section on the GPU,
				// so the layer is dropped until its next rebuild.
				com.butter.opt.chunk.region.TerrainRenderRegionManager.reportBadDraw(
					"index " + maxIdx + " past " + vertexCount[slot] + " vertices", regionKey, sectionNode, layerIdx);
				clearSectionLayerSlotLocked(localIdx, layerIdx);
				return;
			}
			VulkanBufferArena iArena = getOrCreateCustomIndexArenaLocked();
			VulkanBufferArena.Segment oldISeg = indexSegments[slot];
			if (oldISeg != null) {
				iArena.free(oldISeg);
				indexSegments[slot] = null;
			}
			VulkanBufferArena.Segment newISeg = iArena.allocateAndUpload(encoder, indexPayload);
			if (newISeg == null) {
				clearSectionLayerSlotLocked(localIdx, layerIdx);
				return;
			}
			indexSegments[slot] = newISeg;
			firstIndex[slot] = newISeg.offset() / customIndexType.bytes;
			indexMode[slot] = (customIndexType == IndexType.SHORT) ? INDEX_MODE_CUSTOM_SHORT : INDEX_MODE_CUSTOM_INT;
		} else {
			VulkanBufferArena.Segment oldISeg = indexSegments[slot];
			if (oldISeg != null && customIndexArena != null) {
				customIndexArena.free(oldISeg);
				indexSegments[slot] = null;
			}
			firstIndex[slot] = 0;
			indexMode[slot] = INDEX_MODE_SHARED_QUAD;
		}

		indexCount[slot] = Math.max(0, drawIndexCount);
		byte bit = (byte) (1 << layerIdx);
		if ((layerFlags[localIdx] & bit) == 0 && indexCount[slot] > 0) {
			layerFlags[localIdx] |= bit;
			layerCounts[layerIdx]++;
		} else if (indexCount[slot] <= 0) {
			clearSectionLayerSlotLocked(localIdx, layerIdx);
		}
		syncDrawRecordLocked(slot);
	}

	private void syncDrawRecordLocked(int slot) {
		drawVersion++;
		int pb = slot * FACING_STRIDE;
		facingPacked[pb + REC_INDEX_COUNT] = indexCount[slot];
		facingPacked[pb + REC_BASE_VERTEX] = baseVertex[slot];
		facingPacked[pb + REC_FIRST_INDEX] = firstIndex[slot];
		facingPacked[pb + REC_MODE] = indexMode[slot];
		facingPacked[pb + REC_HAS_FACING] = hasFacing[slot] ? 1 : 0;
		facingPacked[pb + REC_SANE_EPOCH] = 0;
	}

	private void setFacingLocked(int slot, QuadFacingSorter.Groups facing, int vertices, boolean customIndex) {
		int gBase = slot * QuadFacingSorter.GROUP_COUNT;
		if (facing == null || customIndex || facing.totalQuads() * 4 != vertices) {
			hasFacing[slot] = false;
			java.util.Arrays.fill(facingQuads, gBase, gBase + QuadFacingSorter.GROUP_COUNT, 0);
			return;
		}
		System.arraycopy(facing.quadCounts(), 0, facingQuads, gBase, QuadFacingSorter.GROUP_COUNT);
		System.arraycopy(facing.planes(), 0, facingPlanes, slot * 6, 6);
		int pb = slot * FACING_STRIDE;
		int[] counts = facing.quadCounts();
		float[] planes = facing.planes();
		int mask = 0;
		for (int g = 0; g < QuadFacingSorter.GROUP_COUNT; g++) {
			facingPacked[pb + g] = counts[g];
			if (counts[g] != 0) {
				mask |= 1 << g;
			}
		}
		for (int d = 0; d < 6; d++) {
			facingPacked[pb + FACING_PLANES_AT + d] = Float.floatToRawIntBits(planes[d]);
			if (counts[d + 1] != 0 && !Float.isNaN(planes[d])) {
				facingPlaneMin = Math.min(facingPlaneMin, planes[d]);
				facingPlaneMax = Math.max(facingPlaneMax, planes[d]);
			}
		}
		facingPacked[pb + FACING_MASK_AT] = mask;
		hasFacing[slot] = true;
	}

	/** @return whether the section had geometry here */
	public synchronized boolean removeSubchunk(long sectionNode) {
		int localIdx = localIndex(sectionNode);
		animSprites[localIdx] = null;
		visibilityMasks[localIdx] = com.butter.opt.visibility.BitwiseVisibilityMask.ALL_VISIBLE_MASK;
		if (layerFlags[localIdx] == 0) {
			return false;
		}
		for (int layerIdx = 0; layerIdx < LAYER_COUNT; layerIdx++) {
			clearSectionLayerSlotLocked(localIdx, layerIdx);
		}
		dirtyFlags[localIdx] = 0;
		return true;
	}

	private void clearSectionLayerSlotLocked(int localIdx, int layerIdx) {
		int slot = localIdx * LAYER_COUNT + layerIdx;
		hasFacing[slot] = false;
		VulkanBufferArena.Segment vSeg = vertexSegments[slot];
		if (vSeg != null) {
			if (vertexArena != null) {
				vertexArena.free(vSeg);
			}
			vertexSegments[slot] = null;
		}
		VulkanBufferArena.Segment iSeg = indexSegments[slot];
		if (iSeg != null) {
			if (customIndexArena != null) {
				customIndexArena.free(iSeg);
			}
			indexSegments[slot] = null;
		}
		baseVertex[slot] = 0;
		vertexCount[slot] = 0;
		firstIndex[slot] = 0;
		indexCount[slot] = 0;
		indexMode[slot] = INDEX_MODE_SHARED_QUAD;
		syncDrawRecordLocked(slot);

		byte bit = (byte) (1 << layerIdx);
		if ((layerFlags[localIdx] & bit) != 0) {
			layerFlags[localIdx] &= (byte) ~bit;
			if (layerCounts[layerIdx] > 0) {
				layerCounts[layerIdx]--;
			}
		}
	}

	/** Whether {@link #defragmentStep} has anything to do. */
	public synchronized boolean needsDefragment() {
		return (vertexArena != null && vertexArena.getFreeGapCount() > 2)
			|| (customIndexArena != null && customIndexArena.getFreeGapCount() > 2)
			|| (vertexArena != null && vertexArena.wantsTrim())
			|| (customIndexArena != null && customIndexArena.wantsTrim());
	}

	public synchronized int defragmentStep(CommandEncoder encoder, int maxMoves) {
		int moves = 0;
		if (vertexArena != null && vertexArena.getFreeGapCount() > 2) {
			moves += vertexArena.defragmentStep(encoder, maxMoves, this::onVertexSegmentRelocatedLocked);
		}
		if (customIndexArena != null && customIndexArena.getFreeGapCount() > 2 && moves < maxMoves) {
			moves += customIndexArena.defragmentStep(encoder, maxMoves - moves, this::onIndexSegmentRelocatedLocked);
		}
		// Once the tail is empty, give the unused VRAM back (offsets stay, so draws need no rebuild).
		if (vertexArena != null) {
			vertexArena.trimToFit(encoder);
		}
		if (customIndexArena != null) {
			customIndexArena.trimToFit(encoder);
		}
		return moves;
	}

	private void onVertexSegmentRelocatedLocked(VulkanBufferArena.Segment seg, int oldOffset, int newOffset) {
		for (int slot = 0; slot < vertexSegments.length; slot++) {
			if (vertexSegments[slot] == seg) {
				baseVertex[slot] = newOffset / vertexStrideBytes;
				syncDrawRecordLocked(slot);
				com.butter.api.vulkan.ButterVulkanApi api = com.butter.api.vulkan.ButterVulkanApi.getInstance();
				if (api.hasSectionGeometryListeners()) {
					api.notifySectionLayerMoved(sectionNodes[slot / LAYER_COUNT],
						ChunkSectionLayer.values()[slot % LAYER_COUNT], regionKey, baseVertex[slot]);
				}
				return;
			}
		}
	}

	private void onIndexSegmentRelocatedLocked(VulkanBufferArena.Segment seg, int oldOffset, int newOffset) {
		for (int slot = 0; slot < indexSegments.length; slot++) {
			if (indexSegments[slot] == seg) {
				int idxBytes = (indexMode[slot] == INDEX_MODE_CUSTOM_SHORT) ? 2 : 4;
				firstIndex[slot] = newOffset / idxBytes;
				syncDrawRecordLocked(slot);
				return;
			}
		}
	}

	public synchronized void releaseGpuArenas(boolean immediateClose) {
		drawVersion++;
		Arrays.fill(vertexSegments, null);
		Arrays.fill(indexSegments, null);
		Arrays.fill(layerFlags, (byte) 0);
		Arrays.fill(dirtyFlags, (byte) 0);
		Arrays.fill(baseVertex, 0);
		Arrays.fill(hasFacing, false);
		Arrays.fill(facingPacked, 0);
		Arrays.fill(vertexCount, 0);
		Arrays.fill(firstIndex, 0);
		Arrays.fill(indexCount, 0);
		Arrays.fill(indexMode, INDEX_MODE_SHARED_QUAD);
		Arrays.fill(layerCounts, 0);
		Arrays.fill(visibilityMasks, com.butter.opt.visibility.BitwiseVisibilityMask.ALL_VISIBLE_MASK);
		visibleCount = 0;

		if (vertexArena != null) {
			vertexArena.reset(immediateClose);
			vertexArena = null;
		}
		if (customIndexArena != null) {
			customIndexArena.reset(immediateClose);
			customIndexArena = null;
		}
	}

	public void clear() {
		releaseGpuArenas(false);
	}

	private VulkanBufferArena getOrCreateVertexArenaLocked() {
		if (vertexArena == null) {
			vertexArena = RegionBufferPool.getInstance().createVertexArena(regionKey, vertexStrideBytes);
			RegionBufferPool.getInstance().registerRegion(this);
		}
		return vertexArena;
	}

	private VulkanBufferArena getOrCreateCustomIndexArenaLocked() {
		if (customIndexArena == null) {
			customIndexArena = RegionBufferPool.getInstance().createCustomIndexArena(regionKey);
		}
		return customIndexArena;
	}

	public int getVertexStrideBytes() {
		return vertexStrideBytes;
	}

	public VulkanBufferArena getVertexArena() {
		return vertexArena;
	}

	public VulkanBufferArena getCustomIndexArena() {
		return customIndexArena;
	}

	/**
	 * Whether the draw of this slot stays inside its own buffers. A draw that does not would make the
	 * GPU read past them (garbage or huge triangles), which can hang the GPU until the driver resets it.
	 *
	 * @param vertexCapBytes the vertex arena capacity, read once per region by the caller
	 * @param indexCapBytes the custom index arena capacity (0 when it has none)
	 * @param sharedQuadIndices the shared quad index buffer capacity, in indices
	 */
	public boolean isDrawSlotSane(int slot, int vertexCapBytes, int indexCapBytes, int sharedQuadIndices) {
		int idx = indexCount[slot];
		int vc = vertexCount[slot];
		VulkanBufferArena.Segment vSeg = vertexSegments[slot];
		if (idx <= 0 || vc <= 0 || vSeg == null) {
			return false;
		}
		if (vSeg.offset() / vertexStrideBytes != baseVertex[slot]
			|| (long) vc * vertexStrideBytes > vSeg.capacity()
			|| (long) vSeg.offset() + vSeg.capacity() > vertexCapBytes) {
			return false;
		}
		byte mode = indexMode[slot];
		if (mode == INDEX_MODE_SHARED_QUAD) {
			// Quad q reads vertices 4q..4q+3; the facing path draws every quad of the slot.
			int quads = hasFacing[slot] ? vc / 4 : (idx + 5) / 6;
			return (long) quads * 4 <= vc && (long) Math.max(idx, quads * 6) <= sharedQuadIndices;
		}
		VulkanBufferArena.Segment iSeg = indexSegments[slot];
		if (iSeg == null) {
			return false;
		}
		int bytes = mode == INDEX_MODE_CUSTOM_SHORT ? 2 : 4;
		return iSeg.offset() / bytes == firstIndex[slot]
			&& (long) idx * bytes <= iSeg.capacity()
			&& (long) iSeg.offset() + iSeg.capacity() <= indexCapBytes;
	}

	/** Largest index in a custom index payload, without moving its position. */
	private static long maxIndex(ByteBuffer payload, IndexType type) {
		long max = -1L;
		int start = payload.position();
		int end = payload.limit();
		if (type == IndexType.SHORT) {
			for (int p = start; p + 1 < end; p += 2) {
				max = Math.max(max, payload.getShort(p) & 0xFFFF);
			}
		} else {
			for (int p = start; p + 3 < end; p += 4) {
				max = Math.max(max, payload.getInt(p) & 0xFFFFFFFFL);
			}
		}
		return max;
	}

	public boolean isEmpty() {
		return layerCounts[0] == 0 && layerCounts[1] == 0 && layerCounts[2] == 0;
	}

	public int getSubchunkCount(ChunkSectionLayer layer) {
		return layer != null ? layerCounts[layer.ordinal()] : 0;
	}

	public int getActiveSegmentCount() {
		int count = vertexArena != null ? vertexArena.getActiveSegmentCount() : 0;
		if (customIndexArena != null) {
			count += customIndexArena.getActiveSegmentCount();
		}
		return count;
	}

	public long getTotalReusedAllocations() {
		long reused = vertexArena != null ? vertexArena.getTotalReusedCount() : 0L;
		if (customIndexArena != null) {
			reused += customIndexArena.getTotalReusedCount();
		}
		return reused;
	}

	public long getUsedGpuBytes() {
		long bytes = vertexArena != null ? vertexArena.getUsedBytes() : 0L;
		if (customIndexArena != null) {
			bytes += customIndexArena.getUsedBytes();
		}
		return bytes;
	}

	public long getAllocatedGpuBytes() {
		long bytes = vertexArena != null ? vertexArena.getTotalCapacityBytes() : 0L;
		if (customIndexArena != null) {
			bytes += customIndexArena.getTotalCapacityBytes();
		}
		return bytes;
	}

	public double distanceSqTo(double x, double y, double z) {
		double dx = centerBlockX - x;
		double dy = centerBlockY - y;
		double dz = centerBlockZ - z;
		return dx * dx + dy * dy + dz * dz;
	}

	public long getRegionKey() {
		return regionKey;
	}

	public int getRegionX() {
		return regionX;
	}

	public int getRegionY() {
		return regionY;
	}

	public int getRegionZ() {
		return regionZ;
	}

	public int getMinBlockX() {
		return minBlockX;
	}

	public int getMinBlockY() {
		return minBlockY;
	}

	public int getMinBlockZ() {
		return minBlockZ;
	}

	public int getMaxBlockX() {
		return maxBlockX;
	}

	public int getMaxBlockY() {
		return maxBlockY;
	}

	public int getMaxBlockZ() {
		return maxBlockZ;
	}

	public double getCenterBlockX() {
		return centerBlockX;
	}

	public double getCenterBlockY() {
		return centerBlockY;
	}

	public double getCenterBlockZ() {
		return centerBlockZ;
	}
}
