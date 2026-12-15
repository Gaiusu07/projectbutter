package com.butter.opt.chunk.region;

import com.butter.api.vulkan.PreparedTerrainPass;
import com.butter.api.vulkan.TerrainPassRequest;
import com.butter.core.ButterClientMod;
import com.butter.opt.chunk.buffer.SharedQuadIndexBuffer;
import com.butter.opt.chunk.buffer.VulkanBufferArena;
import com.butter.opt.chunk.mesh.QuadFacingSorter;
import com.butter.opt.pacing.FramePacingBudget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import org.joml.FrustumIntersection;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds and draws extra terrain passes (shadow cascades, reflections) from the geometry Butter
 * already keeps resident, with the caller's camera. Uses its own buffer rings so it never touches
 * the main pass's prepared commands.
 */
public final class AuxTerrainPassRenderer {
	private static final AuxTerrainPassRenderer INSTANCE = new AuxTerrainPassRenderer();

	private static final int RING_SLOTS = 3;
	/** Passes one frame may prepare (shadow cascades plus a few extras). */
	public static final int MAX_PASSES_PER_FRAME = 8;
	private static final int INFO_BYTES = 16;
	private static final int CMD_BYTES = RenderPass.INDIRECT_INDEXED_DRAW_SIZE;
	private static final int LAYER_COUNT = RenderRegion.LAYER_COUNT;
	private static final float[][] GROUP_NORMALS = {
		{ 0, -1, 0 }, { 0, 1, 0 }, { 0, 0, -1 }, { 0, 0, 1 }, { -1, 0, 0 }, { 1, 0, 0 }
	};

	private final GpuBuffer[] infoRing = new GpuBuffer[RING_SLOTS * MAX_PASSES_PER_FRAME];
	private final int[] infoCap = new int[RING_SLOTS * MAX_PASSES_PER_FRAME];
	private final GpuBuffer[] cmdRing = new GpuBuffer[RING_SLOTS * MAX_PASSES_PER_FRAME];
	private final int[] cmdCap = new int[RING_SLOTS * MAX_PASSES_PER_FRAME];
	private final List<GpuBuffer> retired = new ArrayList<>();

	private ByteBuffer infoStaging = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.LITTLE_ENDIAN);
	private ByteBuffer cmdStaging = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.LITTLE_ENDIAN);
	private final List<RenderRegion> regionScratch = new ArrayList<>();
	private final FrustumIntersection frustum = new FrustumIntersection();
	private final boolean[] groupKeep = new boolean[QuadFacingSorter.GROUP_COUNT];

	private long currentFrame = Long.MIN_VALUE;
	private int passesThisFrame;
	private long lastPreparedSections;
	private long lastPreparedCommands;
	private long totalPasses;

	private AuxTerrainPassRenderer() {
	}

	public static AuxTerrainPassRenderer getInstance() {
		return INSTANCE;
	}

	/** Must be called with no render pass open: it uploads the pass's commands. */
	public PreparedTerrainPass prepare(TerrainPassRequest request) {
		RenderSystem.assertOnRenderThread();
		TerrainRenderRegionManager manager = TerrainRenderRegionManager.getInstance();
		if (request == null || !manager.ownsTerrainUploads()) {
			return PreparedTerrainPass.EMPTY;
		}
		long frame = FramePacingBudget.getInstance().getFrameNumber();
		if (frame != currentFrame) {
			currentFrame = frame;
			passesThisFrame = 0;
			closeRetired();
		}
		if (passesThisFrame >= MAX_PASSES_PER_FRAME) {
			ButterClientMod.LOGGER.warn("[Butter] Terrain pass '{}' dropped: more than {} passes in one frame",
				request.label(), MAX_PASSES_PER_FRAME);
			return PreparedTerrainPass.EMPTY;
		}
		GpuDevice device = RenderSystem.tryGetDevice();
		if (device == null) {
			return PreparedTerrainPass.EMPTY;
		}

		Matrix4fc cull = request.cullMatrix();
		if (cull != null) {
			frustum.set(cull, false);
		}
		double ox = request.originX();
		double oy = request.originY();
		double oz = request.originZ();
		float maxDist = request.maxDistanceBlocks();
		double maxDistSq = maxDist > 0 ? (double) (maxDist + 16) * (maxDist + 16) : Double.MAX_VALUE;
		long[] facingCulled = new long[1];
		computeGroupKeep(request);
		boolean filterFaces = effectiveFilter(request) != TerrainPassRequest.FaceFilter.ALL;

		ChunkSectionLayer[] layers = request.layers();
		manager.collectRegions(regionScratch);
		infoStaging.clear();
		cmdStaging.clear();

		// Per layer, a list of (region, cmdStart, cmdCount, indexMode) batches.
		List<AuxBatch>[] batches = newBatchLists();
		int sections = 0;
		int commands = 0;

		for (RenderRegion region : regionScratch) {
			VulkanBufferArena vArena = region.getVertexArena();
			if (vArena == null || vArena.getGpuBuffer() == null) {
				continue;
			}
			int regionSections = 0;
			int[] auxLocals = auxLocalScratch(region);
			for (int local = 0; local < region.layerFlags.length; local++) {
				if (region.layerFlags[local] == 0) {
					continue;
				}
				double minX = region.originX[local] - ox;
				double minY = region.originY[local] - oy;
				double minZ = region.originZ[local] - oz;
				if (maxDist > 0) {
					double cx = minX + 8;
					double cz = minZ + 8;
					if (cx * cx + cz * cz > maxDistSq) {
						continue;
					}
				}
				if (cull != null && !frustum.testAab(
					(float) minX, (float) minY, (float) minZ,
					(float) minX + 16f, (float) minY + 16f, (float) minZ + 16f)) {
					continue;
				}
				ensureInfo(sections + 1);
				infoStaging.putInt(region.originX[local]);
				infoStaging.putInt(region.originY[local]);
				infoStaging.putInt(region.originZ[local]);
				infoStaging.putFloat(1.0f);
				auxLocals[regionSections++] = local;
				auxLocals[RenderRegion.REGION_VOLUME + local] = sections;
				sections++;
			}
			if (regionSections == 0) {
				continue;
			}
			for (ChunkSectionLayer layer : layers) {
				int layerIdx = layer.ordinal();
				byte layerBit = (byte) (1 << layerIdx);
				for (byte mode = RenderRegion.INDEX_MODE_SHARED_QUAD; mode <= RenderRegion.INDEX_MODE_CUSTOM_INT; mode++) {
					if (mode != RenderRegion.INDEX_MODE_SHARED_QUAD) {
						VulkanBufferArena ci = region.getCustomIndexArena();
						if (ci == null || ci.getGpuBuffer() == null) {
							break;
						}
					}
					int start = commands;
					for (int k = 0; k < regionSections; k++) {
						int local = auxLocals[k];
						if ((region.layerFlags[local] & layerBit) == 0) {
							continue;
						}
						int slot = local * LAYER_COUNT + layerIdx;
						int idxCount = region.indexCount[slot];
						if (idxCount <= 0 || region.indexMode[slot] != mode) {
							continue;
						}
						int info = auxLocals[RenderRegion.REGION_VOLUME + local];
						if (filterFaces && mode == RenderRegion.INDEX_MODE_SHARED_QUAD && region.hasFacing[slot]) {
							commands += emitFiltered(region, slot, info, commands, facingCulled);
							continue;
						}
						ensureCmd(commands + 1);
						cmdStaging.putInt(idxCount);
						cmdStaging.putInt(1);
						cmdStaging.putInt(region.firstIndex[slot]);
						cmdStaging.putInt(region.baseVertex[slot]);
						cmdStaging.putInt(info);
						commands++;
					}
					if (commands > start) {
						batches[layerIdx].add(new AuxBatch(region, start, commands - start, mode));
					}
				}
			}
		}
		regionScratch.clear();

		lastPreparedSections = sections;
		lastPreparedCommands = commands;
		if (sections == 0 || commands == 0) {
			return PreparedTerrainPass.EMPTY;
		}

		int ringIdx = (int) Math.floorMod(frame, RING_SLOTS) * MAX_PASSES_PER_FRAME + passesThisFrame;
		passesThisFrame++;
		totalPasses++;
		int infoLen = sections * INFO_BYTES;
		int cmdLen = commands * CMD_BYTES;
		GpuBuffer infoBuf = ensure(device, infoRing, infoCap, ringIdx, infoLen,
			GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, "Butter Aux ChunkSectionInfo #" + ringIdx);
		GpuBuffer cmdBuf = ensure(device, cmdRing, cmdCap, ringIdx, cmdLen,
			GpuBuffer.USAGE_INDIRECT_PARAMETERS | GpuBuffer.USAGE_COPY_DST, "Butter Aux IndirectCmd #" + ringIdx);
		infoStaging.flip();
		cmdStaging.flip();
		CommandEncoder encoder = device.createCommandEncoder();
		encoder.writeToBuffer(infoBuf.slice(0L, infoLen), infoStaging);
		encoder.writeToBuffer(cmdBuf.slice(0L, cmdLen), cmdStaging);
		encoder.submit();

		return new Prepared(request, frame, infoBuf.slice(0L, infoLen), cmdBuf, batches, sections, commands, facingCulled[0]);
	}

	/**
	 * The face filter actually applied: what the pass asked for, unless the user keeps shadow-pass
	 * face culling off (the default), where every face is drawn so thin walls never leak light.
	 */
	private static TerrainPassRequest.FaceFilter effectiveFilter(TerrainPassRequest request) {
		if (!com.butter.config.ButterConfigManager.get().visibility.shadowPassFaceCulling) {
			return TerrainPassRequest.FaceFilter.ALL;
		}
		return request.faceFilter();
	}

	private void computeGroupKeep(TerrainPassRequest request) {
		groupKeep[QuadFacingSorter.UNASSIGNED] = true;
		Vector3fc d = request.viewDirection();
		TerrainPassRequest.FaceFilter filter = effectiveFilter(request);
		for (int g = 1; g < QuadFacingSorter.GROUP_COUNT; g++) {
			if (d == null || filter == TerrainPassRequest.FaceFilter.ALL) {
				groupKeep[g] = true;
				continue;
			}
			float[] n = GROUP_NORMALS[g - 1];
			float dot = n[0] * d.x() + n[1] * d.y() + n[2] * d.z();
			// Faces exactly edge-on to the view are kept by both filters.
			groupKeep[g] = filter == TerrainPassRequest.FaceFilter.TOWARD_VIEW ? dot < 1e-4f : dot > -1e-4f;
		}
	}

	private int emitFiltered(RenderRegion region, int slot, int info, int cmdIndex, long[] culledOut) {
		int gBase = slot * QuadFacingSorter.GROUP_COUNT;
		int baseVertex = region.baseVertex[slot];
		int written = 0;
		int cursor = 0;
		int runStart = -1;
		int runQuads = 0;
		for (int g = 0; g < QuadFacingSorter.GROUP_COUNT; g++) {
			int quads = region.facingQuads[gBase + g];
			if (quads == 0) {
				continue;
			}
			if (groupKeep[g]) {
				if (runStart < 0) {
					runStart = cursor;
				}
				runQuads += quads;
			} else {
				culledOut[0] += quads;
				if (runStart >= 0) {
					putQuadRange(runStart, runQuads, baseVertex, info, cmdIndex + written++);
					runStart = -1;
					runQuads = 0;
				}
			}
			cursor += quads;
		}
		if (runStart >= 0) {
			putQuadRange(runStart, runQuads, baseVertex, info, cmdIndex + written++);
		}
		return written;
	}

	private void putQuadRange(int firstQuad, int quads, int baseVertex, int info, int cmdIndex) {
		ensureCmd(cmdIndex + 1);
		cmdStaging.putInt(quads * 6);
		cmdStaging.putInt(1);
		cmdStaging.putInt(firstQuad * 6);
		cmdStaging.putInt(baseVertex);
		cmdStaging.putInt(info);
	}

	private final java.util.IdentityHashMap<RenderRegion, int[]> auxLocalMap = new java.util.IdentityHashMap<>();

	private int[] auxLocalScratch(RenderRegion region) {
		// [0, VOLUME): visible locals in order; [VOLUME, 2*VOLUME): info index by local.
		int[] arr = auxLocalMap.get(region);
		if (arr == null) {
			if (auxLocalMap.size() > 4096) {
				auxLocalMap.clear();
			}
			arr = new int[RenderRegion.REGION_VOLUME * 2];
			auxLocalMap.put(region, arr);
		}
		return arr;
	}

	@SuppressWarnings("unchecked")
	private static List<AuxBatch>[] newBatchLists() {
		List<AuxBatch>[] lists = new List[LAYER_COUNT];
		for (int i = 0; i < LAYER_COUNT; i++) {
			lists[i] = new ArrayList<>();
		}
		return lists;
	}

	private void ensureInfo(int entries) {
		int needed = entries * INFO_BYTES;
		if (infoStaging.capacity() < needed) {
			ByteBuffer grown = ByteBuffer.allocateDirect(Math.max(needed, infoStaging.capacity() * 2)).order(ByteOrder.LITTLE_ENDIAN);
			infoStaging.flip();
			grown.put(infoStaging);
			infoStaging = grown;
		}
	}

	private void ensureCmd(int entries) {
		int needed = entries * CMD_BYTES;
		if (cmdStaging.capacity() < needed) {
			ByteBuffer grown = ByteBuffer.allocateDirect(Math.max(needed, cmdStaging.capacity() * 2)).order(ByteOrder.LITTLE_ENDIAN);
			cmdStaging.flip();
			grown.put(cmdStaging);
			cmdStaging = grown;
		}
	}

	private GpuBuffer ensure(GpuDevice device, GpuBuffer[] ring, int[] caps, int idx, int needed, int usage, String label) {
		GpuBuffer current = ring[idx];
		if (current != null && !current.isClosed() && caps[idx] >= needed) {
			return current;
		}
		int cap = Integer.highestOneBit(Math.max(Math.max(needed, 4096), caps[idx] * 2));
		if (cap < needed) {
			cap <<= 1;
		}
		final int allocCap = cap;
		GpuBuffer next = device.createBuffer(() -> label + " (" + allocCap + "B)", usage, allocCap);
		if (current != null && !current.isClosed()) {
			retired.add(current); // may still be read by in-flight frames; closed RING_SLOTS frames later
		}
		ring[idx] = next;
		caps[idx] = allocCap;
		return next;
	}

	private long retiredAtFrame = Long.MIN_VALUE;

	private void closeRetired() {
		if (retired.isEmpty()) {
			retiredAtFrame = currentFrame;
			return;
		}
		if (currentFrame - retiredAtFrame < RING_SLOTS + 1) {
			return;
		}
		for (GpuBuffer b : retired) {
			if (!b.isClosed()) {
				b.close();
			}
		}
		retired.clear();
		retiredAtFrame = currentFrame;
	}

	public void reset() {
		for (int i = 0; i < infoRing.length; i++) {
			if (infoRing[i] != null && !infoRing[i].isClosed()) {
				infoRing[i].close();
			}
			if (cmdRing[i] != null && !cmdRing[i].isClosed()) {
				cmdRing[i].close();
			}
			infoRing[i] = null;
			cmdRing[i] = null;
			infoCap[i] = 0;
			cmdCap[i] = 0;
		}
		for (GpuBuffer b : retired) {
			if (!b.isClosed()) {
				b.close();
			}
		}
		retired.clear();
		auxLocalMap.clear();
	}

	public long getLastPreparedSections() {
		return lastPreparedSections;
	}

	public long getLastPreparedCommands() {
		return lastPreparedCommands;
	}

	public long getTotalPasses() {
		return totalPasses;
	}

	private record AuxBatch(RenderRegion region, int cmdStart, int cmdCount, byte indexMode) {
	}

	private static final class Prepared implements PreparedTerrainPass {
		private final TerrainPassRequest request;
		private final long frame;
		private final GpuBufferSlice infoSlice;
		private final GpuBuffer cmdBuffer;
		private final List<AuxBatch>[] batches;
		private final int sections;
		private final int commands;
		private final long facingCulled;

		Prepared(TerrainPassRequest request, long frame, GpuBufferSlice infoSlice, GpuBuffer cmdBuffer,
				List<AuxBatch>[] batches, int sections, int commands, long facingCulled) {
			this.request = request;
			this.frame = frame;
			this.infoSlice = infoSlice;
			this.cmdBuffer = cmdBuffer;
			this.batches = batches;
			this.sections = sections;
			this.commands = commands;
			this.facingCulled = facingCulled;
		}

		@Override
		public boolean draw(RenderPass renderPass) {
			if (renderPass == null || cmdBuffer.isClosed()) {
				return false;
			}
			if (FramePacingBudget.getInstance().getFrameNumber() != frame) {
				ButterClientMod.LOGGER.warn("[Butter] Terrain pass '{}' drawn in a later frame than it was prepared; skipped",
					request.label());
				return false;
			}
			int maxDraws = RenderSystem.getDevice().getDeviceInfo().limits().maxDrawIndirectDrawCount();
			if (maxDraws < 1) {
				return false;
			}
			if (request.terrainUniform() != null) {
				renderPass.setUniform("TerrainUniform", request.terrainUniform());
			}
			if (request.blockAtlas() != null && request.blockAtlasSampler() != null) {
				renderPass.setUniform("Sampler0", request.blockAtlas(), request.blockAtlasSampler());
			}
			if (request.lightmap() != null) {
				renderPass.setUniform("Sampler2", request.lightmap(),
					RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
			}
			renderPass.setVertexBuffer(1, infoSlice);
			GpuBuffer sharedQuad = SharedQuadIndexBuffer.getInstance().getBuffer();
			IndexType sharedType = SharedQuadIndexBuffer.getInstance().getIndexType();
			boolean drew = false;

			for (ChunkSectionLayer layer : request.layers()) {
				List<AuxBatch> list = batches[layer.ordinal()];
				if (list.isEmpty()) {
					continue;
				}
				RenderPipeline pipeline = request.pipeline() != null ? request.pipeline() : layer.pipeline(true);
				if (com.butter.opt.chunk.vertex.CompactTerrainCodec.isActive()) {
					pipeline = com.butter.opt.chunk.vertex.CompactTerrainPipelines.twinOf(pipeline);
					if (pipeline == null) {
						continue; // A custom pipeline that cannot read compact vertices (logged once).
					}
				}
				com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline compiled = com.butter.opt.chunk.vertex.CompactTerrainCodec.isActive()
					? com.butter.opt.chunk.vertex.CompactTerrainPipelines.compile(pipeline)
					: RenderSystem.getCompiledPipeline(pipeline);
				if (compiled == null) {
					continue;
				}
				renderPass.pushDebugGroup(() -> "Butter Aux " + request.label() + " " + layer.label());
				try {
					renderPass.setPipeline(compiled);
					GpuBuffer lastV = null;
					GpuBuffer lastI = null;
					IndexType lastT = null;
					for (AuxBatch batch : list) {
						VulkanBufferArena vArena = batch.region().getVertexArena();
						GpuBuffer vBuf = vArena != null ? vArena.getGpuBuffer() : null;
						if (vBuf == null || vBuf.isClosed() || batch.region().getVertexStrideBytes() != com.butter.opt.chunk.vertex.CompactTerrainCodec.regionStride()) {
							continue;
						}
						GpuBuffer iBuf;
						IndexType iType;
						if (batch.indexMode() == RenderRegion.INDEX_MODE_SHARED_QUAD) {
							iBuf = sharedQuad;
							iType = sharedType;
						} else {
							VulkanBufferArena ia = batch.region().getCustomIndexArena();
							iBuf = ia != null ? ia.getGpuBuffer() : null;
							iType = batch.indexMode() == RenderRegion.INDEX_MODE_CUSTOM_SHORT ? IndexType.SHORT : IndexType.INT;
						}
						if (iBuf == null || iBuf.isClosed()) {
							continue;
						}
						if (vBuf != lastV) {
							renderPass.setVertexBuffer(0, vArena.getGpuBufferSlice());
							lastV = vBuf;
						}
						if (iBuf != lastI || iType != lastT) {
							renderPass.setIndexBuffer(iBuf, iType);
							lastI = iBuf;
							lastT = iType;
						}
						long offset = (long) batch.cmdStart() * CMD_BYTES;
						int remaining = batch.cmdCount();
						while (remaining > 0) {
							int n = Math.min(remaining, maxDraws);
							renderPass.drawIndexedIndirect(cmdBuffer.slice(offset, (long) n * CMD_BYTES), n);
							remaining -= n;
							offset += (long) n * CMD_BYTES;
						}
						drew = true;
					}
				} finally {
					renderPass.popDebugGroup();
				}
			}
			return drew;
		}

		@Override
		public int sectionCount() {
			return sections;
		}

		@Override
		public int drawCommandCount() {
			return commands;
		}

		@Override
		public long quadsCulledByFacing() {
			return facingCulled;
		}
	}
}
