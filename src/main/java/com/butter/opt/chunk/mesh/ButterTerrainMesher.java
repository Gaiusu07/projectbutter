package com.butter.opt.chunk.mesh;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.metrics.ButterDiagnostics;
import com.butter.opt.chunk.BelowFeetSelectiveMesher;
import com.butter.opt.chunk.ChunkMeshBufferPool;
import com.butter.opt.chunk.ConnectedFaceOcclusionCuller;
import com.butter.opt.chunk.cache.SectionMeshCache;
import com.butter.opt.chunk.PrimitiveCubeAoMesher;
import com.butter.opt.chunk.vertex.ButterVertexEncoder;
import com.butter.opt.modpack.ModCompatDetector;
import com.butter.opt.modpack.SectionBiomeLightCache;
import com.butter.opt.quality.SmartTextureAnimationController;
import com.butter.opt.translucency.AsyncTranslucencySorter;
import com.butter.opt.translucency.TranslucentGeometryCollector;
import com.butter.opt.translucency.TranslucentSectionData;
import com.butter.opt.visibility.BitwiseVisibilityMask;
import com.butter.opt.visibility.DirectionalVisGraph;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import net.fabricmc.fabric.api.client.render.fluid.v1.FluidRenderingRegistry;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockModelLighter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.resources.Identifier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Full worker-thread replacement for vanilla chunk section compilation:
 * <ul>
 *   <li>Copies an isolated {@code 18 x 18 x 18} contiguous snapshot ({@link ButterSectionSlice}) once
 *       per section so workers never query {@code ClientLevel} during meshing</li>
 *   <li>Uses pre-cached {@code BlockState} occlusion flags and flat-array primitive AO/smooth lighting</li>
 *   <li>Delegates only custom/FRAPI modded block models per-block directly into Butter's layer builders
 *       without dropping the entire section to vanilla fallback</li>
 *   <li>Invokes active {@code COMPACT} (16B) vs {@code EXTENDED_SHADER} (68B) vertex encoding</li>
 * </ul>
 */
public final class ButterTerrainMesher {
	private static final ChunkSectionLayer[] ALL_LAYERS = ChunkSectionLayer.values();
	private static final Direction[] ALL_DIRS = Direction.values();
	private static final int LAYER_COUNT = ALL_LAYERS.length;

	private static final ButterTerrainMesher INSTANCE = new ButterTerrainMesher();

	private final ThreadLocal<MesherScratch> threadScratch = ThreadLocal.withInitial(MesherScratch::new);
	private final AtomicBoolean fallbackTripped = new AtomicBoolean(false);

	private ButterTerrainMesher() {
		ButterConfigManager.addListener(ignored -> fallbackTripped.set(false));
	}

	public static ButterTerrainMesher getInstance() {
		return INSTANCE;
	}

	public boolean isFallbackTripped() {
		return fallbackTripped.get();
	}

	public boolean isFullMesherEnabled() {
		if (fallbackTripped.get() || ModCompatDetector.getInstance().shouldYieldTerrainRendererToExternal()) {
			return false;
		}
		ButterConfig config = ButterConfigManager.get();
		return config.general.modEnabled
			&& config.vulkanChunk.vulkanPipelineEnabled
			&& config.vulkanChunk.fastPrimitiveCubeMesher;
	}

	public String getDisableReason() {
		if (fallbackTripped.get()) {
			return "fallback_tripped";
		}
		String yieldReason = ModCompatDetector.getInstance().getTerrainYieldReason();
		if (yieldReason != null) {
			return "compat:" + yieldReason;
		}
		ButterConfig config = ButterConfigManager.get();
		if (!config.general.modEnabled) {
			return "mod_disabled";
		}
		if (!config.vulkanChunk.vulkanPipelineEnabled) {
			return "vulkan_pipeline_off";
		}
		if (!config.vulkanChunk.fastPrimitiveCubeMesher) {
			return "fast_mesher_off";
		}
		return null;
	}

	/**
	 * Water or lava with the same fluid on all six sides: vanilla looks at every neighbour, finds no face to draw
	 * and returns. Most fluid blocks of an ocean are like that. Fluids a mod draws itself always go through.
	 */
	private static boolean isFluidEnclosed(ButterSectionSlice slice, int idx, FluidState fluidState) {
		Fluid type = fluidState.getType();
		if ((type != Fluids.WATER && type != Fluids.FLOWING_WATER && type != Fluids.LAVA && type != Fluids.FLOWING_LAVA)
			|| FluidRenderingRegistry.getOverride(type) != null) {
			return false;
		}
		for (int stride : ButterSectionSlice.NEIGHBOR_STRIDES) {
			FluidState neighbor = slice.fluidStates[idx + stride];
			if (neighbor == null || !neighbor.getType().isSame(type)) {
				return false;
			}
		}
		return true;
	}

	public SectionCompiler.Results compileSection(
		SectionPos sectionPos,
		RenderSectionRegion region,
		VertexSorting vertexSorting,
		SectionBufferBuilderPack pack,
		boolean ambientOcclusion,
		boolean cutoutLeaves,
		BlockStateModelSet blockModelSet,
		FluidStateModelSet fluidModelSet,
		BlockColors blockColors
	) {
		if (!isFullMesherEnabled() || sectionPos == null || region == null || pack == null) {
			return null;
		}

		MesherScratch scratch = threadScratch.get();
		try {
			SectionCompiler.Results results = new SectionCompiler.Results();

			ButterSectionSlice slice = scratch.slice;
			slice.populate(sectionPos, region);
			SectionMeshCache cache = SectionMeshCache.getInstance();
			if (!slice.hasNonAirInterior()) {
				cache.skip();
				long sNode = sectionPos.asLong();
				results.visibilitySet = DirectionalVisGraph.toVisibilitySet(BitwiseVisibilityMask.ALL_VISIBLE_MASK);
				AsyncTranslucencySorter.getInstance().registerSectionData(sNode, TranslucentSectionData.none(sNode));
				SmartTextureAnimationController.getInstance().registerSectionAnimatedSprites(sNode, null);
				ButterDiagnostics.getInstance().recordSectionCompiled();
				ButterDiagnostics.getInstance().recordMesherStats(0L, 0L, true, false);
				return results;
			}

			SectionBiomeLightCache.bindSectionSlice(slice);

			int lodLevel = com.butter.opt.chunk.lod.SectionLod.levelForCompile(sectionPos);
			if (cache.begin(sectionPos, slice, blockModelSet, ambientOcclusion, cutoutLeaves, lodLevel)) {
				SectionCompiler.Results stored = cache.reuse(slice, pack, vertexSorting);
				if (stored != null) {
					ButterDiagnostics.getInstance().recordSectionCompiled();
					return stored;
				}
			}
			scratch.storable = true;

			long visBitmask = DirectionalVisGraph.computeVisibilityBitmask(slice);

			BelowFeetSelectiveMesher belowFeet = BelowFeetSelectiveMesher.getInstance();
			PrimitiveCubeAoMesher aoMesher = PrimitiveCubeAoMesher.getInstance();
			ConnectedFaceOcclusionCuller faceCuller = ConnectedFaceOcclusionCuller.getInstance();

			belowFeet.beginSection(sectionPos, region);
			aoMesher.beginSection(sectionPos);
			faceCuller.beginSection();
			boolean leanMesh = LeanMeshCulling.isEnabled();
			ChunkMeshBufferPool.getInstance().onCompileBegin(sectionPos);

			scratch.resetSectionBuilders(pack, ambientOcclusion, blockModelSet, fluidModelSet, blockColors);
			QuadMaterialRecorder materials = QuadMaterialRecorder.beginIfActive();

			int baseX = SectionPos.sectionToBlockCoord(sectionPos.getX());
			int baseY = SectionPos.sectionToBlockCoord(sectionPos.getY());
			int baseZ = SectionPos.sectionToBlockCoord(sectionPos.getZ());

			BlockPos.MutableBlockPos pos = scratch.scratchPos;
			int localCulledFaces = 0;
			boolean sectionUsedFastPath = false;
			boolean sectionUsedDelegateCustom = false;

			if ((Object) results instanceof FacingGroupsHolder lodHolder) {
				lodHolder.butter$setLodLevel(lodLevel);
			}
			if (lodLevel == com.butter.opt.chunk.lod.SectionLod.LEVEL_SIMPLIFIED) {
				localCulledFaces += emitSimplified(scratch, slice, results, baseX, baseY, baseZ, cutoutLeaves, blockModelSet, fluidModelSet, blockColors);
				sectionUsedFastPath = true;
			} else {
			for (int ly = 0; ly < 16; ly++) {
				int wy = baseY + ly;
				for (int lz = 0; lz < 16; lz++) {
					int wz = baseZ + lz;
					int rowIdx = slice.localIndex(0, ly, lz);
					for (int lx = 0; lx < 16; lx++, rowIdx++) {
						BlockState state = slice.blockStates[rowIdx];
						if (state == null || state.isAir()) {
							continue;
						}

						int wx = baseX + lx;
						pos.set(wx, wy, wz);
						if (materials != null) {
							materials.mark(scratch.layerBuilders, state);
						}

						if (state.hasBlockEntity()) {
							BlockEntity blockEntity = slice.blockEntityAt(pos);
							if (blockEntity != null) {
								results.blockEntities.add(blockEntity);
							}
						}

						FluidState fluidState = slice.fluidStates[rowIdx];
						if (fluidState != null && !fluidState.isEmpty()) {
							scratch.noteFluid(fluidState);
							scratch.recordFluidSprites(fluidModelSet.get(fluidState));
							if (!isFluidEnclosed(slice, rowIdx, fluidState)) {
								scratch.fluidRenderer.tesselate(slice, pos, scratch.fluidOutput, state, fluidState);
							}
						}

						if (belowFeet.shouldSkipBlockBelowFeet(slice, pos, state)) {
							continue;
						}

						if (state.getRenderShape() != RenderShape.MODEL) {
							continue;
						}

						BlockStateModel model = blockModelSet.get(state);
						if (model == null) {
							continue;
						}
						boolean vanillaModel = model.getClass().getName().startsWith("net.minecraft.");
						if (!vanillaModel) {
							scratch.storable = false;
						}

						boolean forceOpaqueSolid = ModelBlockRenderer.forceOpaque(cutoutLeaves, state);
						float offX = lx;
						float offY = ly;
						float offZ = lz;
						if (state.hasOffsetFunction()) {
							Vec3 offset = state.getOffset(pos);
							offX += (float) offset.x;
							offY += (float) offset.y;
							offZ += (float) offset.z;
						}

						long seed = state.getSeed(pos);

						// Models that override FRAPI's emitQuads (connected textures, emissive layers,
						// dynamic geometry) only produce their real output through the FRAPI renderer.
						FrapiTerrainBridge.Context frapi = scratch.frapi;
						if (frapi != null && FrapiTerrainBridge.modelEmitsCustomQuads(model)) {
							scratch.storable = false;
							scratch.ensureLighterCacheEnabled();
							if (scratch.emitThroughFrapi(frapi, lx, ly, lz, slice, rowIdx, pos, state, model, seed) > 0L) {
								sectionUsedDelegateCustom = true;
							}
							continue;
						}

						// Static path: read the model's baked parts directly.
						scratch.random.setSeed(seed);
						scratch.parts.clear();
						model.collectParts(scratch.random, scratch.parts);
						boolean hasValidParts = hasValidPartQuads(scratch.parts);
						boolean customParts = frapi != null && FrapiTerrainBridge.partsEmitCustomQuads(scratch.parts);
						if (customParts || (!hasValidParts && !vanillaModel)) {
							scratch.storable = false;
							scratch.ensureLighterCacheEnabled();
							long emitted;
							if (frapi != null) {
								emitted = scratch.emitThroughFrapi(frapi, lx, ly, lz, slice, rowIdx, pos, state, model, seed);
							} else {
								long quadsBefore = scratch.localCustomQuads;
								scratch.customQuadForceSolid = forceOpaqueSolid;
								// Integer local position: the renderer applies the model offset itself.
								scratch.customBlockRenderer.tesselateBlock(
									scratch.customQuadOutput, lx, ly, lz, slice, pos, state, model, seed
								);
								emitted = scratch.localCustomQuads - quadsBefore;
							}
							if (emitted > 0L) {
								sectionUsedDelegateCustom = true;
							}
							continue;
						}
						if (!hasValidParts) {
							continue;
						}

						sectionUsedFastPath = true;
						int partCount = scratch.parts.size();
						boolean useAo = ambientOcclusion
							&& state.getLightEmission() == 0
							&& scratch.parts.getFirst().useAmbientOcclusion();

						int seams = leanMesh
							? LeanMeshCulling.seams(state,
								slice.blockStates[rowIdx + ButterSectionSlice.NEIGHBOR_STRIDES[Direction.UP.ordinal()]],
								slice.blockStates[rowIdx + ButterSectionSlice.NEIGHBOR_STRIDES[Direction.DOWN.ordinal()]])
							: 0;
						List<BlockTintSource> tintSources = null;
						int lastTintIdx = -2;
						int lastTintValue = -1;

						for (int pIdx = 0; pIdx < partCount; pIdx++) {
							BlockStateModelPart part = scratch.parts.get(pIdx);

							for (int dirOrd = 0; dirOrd < ALL_DIRS.length; dirOrd++) {
								Direction dir = ALL_DIRS[dirOrd];
								List<BakedQuad> dirQuads = part.getQuads(dir);
								if (dirQuads.isEmpty()) {
									continue;
								}
								if (faceCuller.shouldOmitFaceFast(slice, rowIdx, state, dirOrd)) {
									localCulledFaces++;
									continue;
								}
								BlockState neighbor = slice.blockStates[rowIdx + ButterSectionSlice.NEIGHBOR_STRIDES[dirOrd]];
								if (neighbor != null && !Block.shouldRenderFace(state, neighbor, dir)) {
									localCulledFaces++;
									continue;
								}
								if (neighbor != null && com.butter.opt.chunk.LeafFaceCulling.smartHidden(slice, rowIdx, state, neighbor, dirOrd)) {
									localCulledFaces++;
									continue;
								}

								for (int qIdx = 0, qLen = dirQuads.size(); qIdx < qLen; qIdx++) {
									BakedQuad quad = dirQuads.get(qIdx);
									if (!aoMesher.usesFastAo(slice, quad)) {
										scratch.ensureLighterCacheEnabled();
									}
									aoMesher.computeQuadLighting(
										slice,
										pos,
										rowIdx,
										state,
										quad,
										useAo,
										scratch.fallbackLighter,
										scratch.quadInstance
									);
									int tintIdx = quad.materialInfo().tintIndex();
									if (tintIdx != -1) {
										if (tintIdx != lastTintIdx) {
											if (tintSources == null) {
												tintSources = blockColors.getTintSources(state);
											}
											lastTintIdx = tintIdx;
											lastTintValue = resolveTint(tintSources, tintIdx, state, slice, pos);
										}
										scratch.quadInstance.multiplyColor(lastTintValue);
									}
									ChunkSectionLayer targetLayer = forceOpaqueSolid
										? ChunkSectionLayer.SOLID
										: quad.materialInfo().layer();
									BufferBuilder builder = scratch.getOrBeginLayer(targetLayer);
									builder.putBlockBakedQuad(offX, offY, offZ, quad, scratch.quadInstance);
									scratch.recordQuadSprite(quad);
								}
							}

							List<BakedQuad> generalQuads = part.getQuads(null);
							for (int qIdx = 0, qLen = generalQuads.size(); qIdx < qLen; qIdx++) {
								BakedQuad quad = generalQuads.get(qIdx);
								if (seams != 0 && LeanMeshCulling.onSeam(quad, seams)) {
									continue;
								}
								if (!aoMesher.usesFastAo(slice, quad)) {
									scratch.ensureLighterCacheEnabled();
								}
								aoMesher.computeQuadLighting(
									slice,
									pos,
									rowIdx,
									state,
									quad,
									useAo,
									scratch.fallbackLighter,
									scratch.quadInstance
								);
								int tintIdx = quad.materialInfo().tintIndex();
								if (tintIdx != -1) {
									if (tintIdx != lastTintIdx) {
										if (tintSources == null) {
											tintSources = blockColors.getTintSources(state);
										}
										lastTintIdx = tintIdx;
										lastTintValue = resolveTint(tintSources, tintIdx, state, slice, pos);
									}
									scratch.quadInstance.multiplyColor(lastTintValue);
								}
								ChunkSectionLayer targetLayer = forceOpaqueSolid
									? ChunkSectionLayer.SOLID
									: quad.materialInfo().layer();
								BufferBuilder builder = scratch.getOrBeginLayer(targetLayer);
								builder.putBlockBakedQuad(offX, offY, offZ, quad, scratch.quadInstance);
								scratch.recordQuadSprite(quad);
							}
						}
					}
				}
			}
			}

			if (materials != null) {
				materials.finish(scratch.layerBuilders);
			}
			boolean hasTranslucent = false;
			for (int i = 0; i < LAYER_COUNT; i++) {
				BufferBuilder builder = scratch.layerBuilders[i];
				if (builder == null) {
					continue;
				}
				MeshData meshData = builder.build();
				if (meshData == null) {
					continue;
				}
				ChunkSectionLayer layer = ALL_LAYERS[i];
				if (layer == ChunkSectionLayer.TRANSLUCENT) {
					hasTranslucent = true;
					long sNode = sectionPos.asLong();
					TranslucentSectionData tData = TranslucentGeometryCollector.collectFromMeshData(sNode, meshData);
					AsyncTranslucencySorter.getInstance().registerSectionData(sNode, tData);
					if (vertexSorting != null) {
						results.transparencyState = meshData.sortQuads(pack.buffer(layer), vertexSorting);
					}
				}
				results.renderedLayers.put(layer, meshData);
				if (materials != null) {
					materials.attach(results, layer, meshData);
				}
			}
			if (!hasTranslucent) {
				long sNode = sectionPos.asLong();
				AsyncTranslucencySorter.getInstance().registerSectionData(sNode, TranslucentSectionData.none(sNode));
			}

			results.visibilitySet = DirectionalVisGraph.toVisibilitySet(visBitmask);
			SmartTextureAnimationController.getInstance().registerSectionAnimatedSprites(
				sectionPos.asLong(),
				scratch.animatedSprites.isEmpty() ? null : scratch.animatedSprites.toArray(new Identifier[0])
			);

			cache.recordReads(slice, visBitmask, lodLevel, scratch.animatedSprites, scratch.storable && materials == null);
			endSectionCompile(sectionPos, results);
			if (scratch.frapi != null) {
				// Faces only Butter's connected-face rule removed from mod (FRAPI) blocks.
				localCulledFaces += (int) scratch.frapi.flushLaneStats();
			}
			ButterDiagnostics.getInstance().recordMesherStats(
				localCulledFaces,
				scratch.localCustomQuads,
				sectionUsedFastPath || !sectionUsedDelegateCustom,
				sectionUsedDelegateCustom
			);
			return results;
		} catch (Throwable t) {
			tripFallback("compileSection", t);
			return null;
		} finally {
			if (scratch.lighterCacheEnabled) {
				BlockModelLighter.clearCache();
				scratch.lighterCacheEnabled = false;
			}
			scratch.releaseSectionReferences();
			cleanupThreadContext();
		}
	}

	private static boolean hasValidPartQuads(List<BlockStateModelPart> parts) {
		for (int i = 0, n = parts.size(); i < n; i++) {
			BlockStateModelPart part = parts.get(i);
			if (part == null) {
				continue;
			}
			if (!part.getQuads(null).isEmpty()) {
				return true;
			}
			for (int d = 0; d < ALL_DIRS.length; d++) {
				if (!part.getQuads(ALL_DIRS[d]).isEmpty()) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Distant level of detail: the section is drawn as cells of 2x1x2 blocks (exact height, half the
	 * horizontal resolution). A cell is solid when any of its blocks has a collision shape and draws
	 * each exposed face with the face texture of the block showing on that side, lit flat from the
	 * open block next to it. Blocks without collision (plants, torches) are left out; fluids and
	 * block entities stay exact. Cells only grow (never shrink) the terrain, so no holes open
	 * against neighbouring sections, simplified or not.
	 */
	private int emitSimplified(
		MesherScratch scratch,
		ButterSectionSlice slice,
		SectionCompiler.Results results,
		int baseX,
		int baseY,
		int baseZ,
		boolean cutoutLeaves,
		BlockStateModelSet blockModelSet,
		FluidStateModelSet fluidModelSet,
		BlockColors blockColors
	) {
		boolean[] eligible = scratch.lodEligible;
		boolean[] cellSolid = scratch.lodCellSolid;
		java.util.Arrays.fill(cellSolid, false);
		BlockPos.MutableBlockPos pos = scratch.scratchPos;

		for (int ly = 0; ly < 16; ly++) {
			for (int lz = 0; lz < 16; lz++) {
				int rowIdx = slice.localIndex(0, ly, lz);
				for (int lx = 0; lx < 16; lx++, rowIdx++) {
					int i = (ly << 8) | (lz << 4) | lx;
					BlockState state = slice.blockStates[rowIdx];
					if (state == null || state.isAir()) {
						eligible[i] = false;
						continue;
					}
					pos.set(baseX + lx, baseY + ly, baseZ + lz);
					if (state.hasBlockEntity()) {
						BlockEntity blockEntity = slice.blockEntityAt(pos);
						if (blockEntity != null) {
							results.blockEntities.add(blockEntity);
						}
					}
					FluidState fluidState = slice.fluidStates[rowIdx];
					if (fluidState != null && !fluidState.isEmpty()) {
						scratch.noteFluid(fluidState);
						scratch.recordFluidSprites(fluidModelSet.get(fluidState));
						if (!isFluidEnclosed(slice, rowIdx, fluidState)) {
							scratch.fluidRenderer.tesselate(slice, pos, scratch.fluidOutput, state, fluidState);
						}
					}
					boolean e = state.getRenderShape() == RenderShape.MODEL
						&& !state.getCollisionShape(slice, pos).isEmpty();
					eligible[i] = e;
					if (e) {
						cellSolid[(ly << 6) | ((lz >> 1) << 3) | (lx >> 1)] = true;
					}
				}
			}
		}

		int culled = 0;
		for (int ly = 0; ly < 16; ly++) {
			for (int cz = 0; cz < 8; cz++) {
				for (int cx = 0; cx < 8; cx++) {
					if (!cellSolid[(ly << 6) | (cz << 3) | cx]) {
						continue;
					}
					for (int dirOrd = 0; dirOrd < ALL_DIRS.length; dirOrd++) {
						Direction dir = ALL_DIRS[dirOrd];
						if (!simplifiedFaceExposed(slice, cellSolid, cx, ly, cz, dir)) {
							culled++;
							continue;
						}
						emitSimplifiedFace(scratch, slice, eligible, cx, ly, cz, dir, baseX, baseY, baseZ,
							cutoutLeaves, blockModelSet, blockColors);
					}
				}
			}
		}
		return culled;
	}

	private static boolean simplifiedFaceExposed(ButterSectionSlice slice, boolean[] cellSolid, int cx, int ly, int cz, Direction dir) {
		int ncx = cx + dir.getStepX();
		int nly = ly + dir.getStepY();
		int ncz = cz + dir.getStepZ();
		if (ncx >= 0 && ncx < 8 && nly >= 0 && nly < 16 && ncz >= 0 && ncz < 8) {
			return !cellSolid[(nly << 6) | (ncz << 3) | ncx];
		}
		// Section edge: hidden only when every block across it is a full opaque block.
		int x0 = cx * 2;
		int z0 = cz * 2;
		for (int a = 0; a < 2; a++) {
			for (int b = 0; b < 2; b++) {
				int bx;
				int by;
				int bz;
				switch (dir) {
					case EAST -> { bx = 16; by = ly; bz = z0 + a; if (b == 1) continue; }
					case WEST -> { bx = -1; by = ly; bz = z0 + a; if (b == 1) continue; }
					case SOUTH -> { bx = x0 + a; by = ly; bz = 16; if (b == 1) continue; }
					case NORTH -> { bx = x0 + a; by = ly; bz = -1; if (b == 1) continue; }
					case UP -> { bx = x0 + a; by = 16; bz = z0 + b; }
					default -> { bx = x0 + a; by = -1; bz = z0 + b; }
				}
				BlockState s = slice.blockStates[slice.localIndex(bx, by, bz)];
				if (s == null || !s.isSolidRender()) {
					return true;
				}
			}
		}
		return false;
	}

	private void emitSimplifiedFace(
		MesherScratch scratch,
		ButterSectionSlice slice,
		boolean[] eligible,
		int cx,
		int ly,
		int cz,
		Direction dir,
		int baseX,
		int baseY,
		int baseZ,
		boolean cutoutLeaves,
		BlockStateModelSet blockModelSet,
		BlockColors blockColors
	) {
		// The block showing on this side: one on the cell's face whose own neighbour is open,
		// else any block on the face, else any block of the cell.
		int repLx = -1;
		int repLz = -1;
		int fallbackLx = -1;
		int fallbackLz = -1;
		int faceStride = ButterSectionSlice.NEIGHBOR_STRIDES[dir.ordinal()];
		for (int k = 0; k < 4 && repLx < 0; k++) {
			int lx = cx * 2 + (k & 1);
			int lz = cz * 2 + (k >> 1);
			if (!eligible[(ly << 8) | (lz << 4) | lx]) {
				continue;
			}
			boolean onFace = switch (dir) {
				case EAST -> (k & 1) == 1;
				case WEST -> (k & 1) == 0;
				case SOUTH -> (k >> 1) == 1;
				case NORTH -> (k >> 1) == 0;
				default -> true;
			};
			if (fallbackLx < 0 || onFace) {
				if (fallbackLx < 0 || !onFaceOf(dir, fallbackLx - cx * 2, fallbackLz - cz * 2)) {
					fallbackLx = lx;
					fallbackLz = lz;
				}
			}
			if (onFace) {
				BlockState out = slice.blockStates[slice.localIndex(lx, ly, lz) + faceStride];
				if (out == null || !out.isSolidRender()) {
					repLx = lx;
					repLz = lz;
				}
			}
		}
		if (repLx < 0) {
			repLx = fallbackLx;
			repLz = fallbackLz;
		}
		if (repLx < 0) {
			return;
		}
		int rowIdx = slice.localIndex(repLx, ly, repLz);
		BlockState state = slice.blockStates[rowIdx];
		BlockStateModel model = state != null ? blockModelSet.get(state) : null;
		if (model == null) {
			return;
		}
		if (!model.getClass().getName().startsWith("net.minecraft.")) {
			scratch.storable = false;
		}
		BlockPos.MutableBlockPos pos = scratch.scratchPos;
		pos.set(baseX + repLx, baseY + ly, baseZ + repLz);
		scratch.random.setSeed(state.getSeed(pos));
		scratch.parts.clear();
		model.collectParts(scratch.random, scratch.parts);
		boolean forceOpaqueSolid = ModelBlockRenderer.forceOpaque(cutoutLeaves, state);
		PrimitiveCubeAoMesher aoMesher = PrimitiveCubeAoMesher.getInstance();
		List<BlockTintSource> tintSources = null;
		TextureAtlasSprite[] seen = scratch.lodSeenSprites;
		int seenCount = 0;
		float offX = cx * 2;
		float offZ = cz * 2;

		for (int pass = 0; pass < 2; pass++) {
			for (int pIdx = 0, pn = scratch.parts.size(); pIdx < pn; pIdx++) {
				BlockStateModelPart part = scratch.parts.get(pIdx);
				if (part == null) {
					continue;
				}
				List<BakedQuad> quads = part.getQuads(pass == 0 ? dir : null);
				for (int qIdx = 0, qn = quads.size(); qIdx < qn; qIdx++) {
					BakedQuad quad = quads.get(qIdx);
					if (quad.direction() != dir || quad.materialInfo() == null) {
						continue;
					}
					// One quad per texture: stairs and slabs bring several faces of one texture.
					TextureAtlasSprite sprite = quad.materialInfo().sprite();
					boolean dup = false;
					for (int s = 0; s < seenCount; s++) {
						if (seen[s] == sprite) {
							dup = true;
							break;
						}
					}
					if (dup || seenCount == seen.length) {
						continue;
					}
					BakedQuad[] shaped = scratch.simplifiedQuads(quad);
					if (shaped == null) {
						continue;
					}
					seen[seenCount++] = sprite;
					// Lit as a full face of the block showing on this side, drawn over the whole cell.
					aoMesher.computeQuadLighting(slice, pos, rowIdx, state, shaped[0], false,
						scratch.fallbackLighter, scratch.quadInstance);
					int tintIdx = quad.materialInfo().tintIndex();
					if (tintIdx != -1) {
						if (tintSources == null) {
							tintSources = blockColors.getTintSources(state);
						}
						scratch.quadInstance.multiplyColor(resolveTint(tintSources, tintIdx, state, slice, pos));
					}
					ChunkSectionLayer layer = forceOpaqueSolid ? ChunkSectionLayer.SOLID : quad.materialInfo().layer();
					scratch.getOrBeginLayer(layer).putBlockBakedQuad(offX, ly, offZ, shaped[1], scratch.quadInstance);
					scratch.recordQuadSprite(quad);
				}
			}
		}
	}

	private static boolean onFaceOf(Direction dir, int ox, int oz) {
		return switch (dir) {
			case EAST -> ox == 1;
			case WEST -> ox == 0;
			case SOUTH -> oz == 1;
			case NORTH -> oz == 0;
			default -> true;
		};
	}

	/**
	 * Stretches a face to the full block face ([0] , for lighting) and to the 2x1x2 cell ([1]),
	 * keeping its vertex order and texture coordinates; null when the quad is not an axis-aligned
	 * rectangle facing its direction.
	 */
	static BakedQuad[] buildSimplifiedQuads(BakedQuad quad) {
		Direction dir = quad.direction();
		float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
		float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
		for (int v = 0; v < 4; v++) {
			org.joml.Vector3fc p = quad.position(v);
			minX = Math.min(minX, p.x());
			minY = Math.min(minY, p.y());
			minZ = Math.min(minZ, p.z());
			maxX = Math.max(maxX, p.x());
			maxY = Math.max(maxY, p.y());
			maxZ = Math.max(maxZ, p.z());
		}
		Direction.Axis axis = dir.getAxis();
		float eps = 1.0e-4f;
		if ((axis != Direction.Axis.X && maxX - minX < eps)
			|| (axis != Direction.Axis.Y && maxY - minY < eps)
			|| (axis != Direction.Axis.Z && maxZ - minZ < eps)) {
			return null;
		}
		float plane = dir.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 1.0f : 0.0f;
		org.joml.Vector3f[] full = new org.joml.Vector3f[4];
		org.joml.Vector3f[] cell = new org.joml.Vector3f[4];
		for (int v = 0; v < 4; v++) {
			org.joml.Vector3fc p = quad.position(v);
			float x = axis == Direction.Axis.X ? plane : snap(p.x(), minX, maxX);
			float y = axis == Direction.Axis.Y ? plane : snap(p.y(), minY, maxY);
			float z = axis == Direction.Axis.Z ? plane : snap(p.z(), minZ, maxZ);
			full[v] = new org.joml.Vector3f(x, y, z);
			cell[v] = new org.joml.Vector3f(x * 2.0f, y, z * 2.0f);
		}
		BakedQuad fullQuad = new BakedQuad(full[0], full[1], full[2], full[3],
			quad.packedUV(0), quad.packedUV(1), quad.packedUV(2), quad.packedUV(3), dir, quad.materialInfo());
		BakedQuad cellQuad = new BakedQuad(cell[0], cell[1], cell[2], cell[3],
			quad.packedUV(0), quad.packedUV(1), quad.packedUV(2), quad.packedUV(3), dir, quad.materialInfo());
		return new BakedQuad[] {fullQuad, cellQuad};
	}

	private static float snap(float value, float min, float max) {
		return (value - min) <= (max - value) ? 0.0f : 1.0f;
	}

	private static int resolveTint(
		List<BlockTintSource> sources,
		int tintIdx,
		BlockState state,
		ButterSectionSlice slice,
		BlockPos pos
	) {
		if (sources == null || tintIdx < 0 || tintIdx >= sources.size()) {
			return -1;
		}
		BlockTintSource source = sources.get(tintIdx);
		if (source != null && !source.getClass().getName().startsWith("net.minecraft.")) {
			slice.markForeignRead();
		}
		return source != null ? source.colorInWorld(state, slice, pos) : -1;
	}

	public void beginSectionCompile(SectionPos sectionPos, RenderSectionRegion region) {
		if (fallbackTripped.get()) {
			return;
		}
		try {
			BelowFeetSelectiveMesher.getInstance().beginSection(sectionPos, region);
			PrimitiveCubeAoMesher.getInstance().beginSection(sectionPos);
			ConnectedFaceOcclusionCuller.getInstance().beginSection();
			SectionBiomeLightCache.beginThreadSlice(sectionPos);
			ChunkMeshBufferPool.getInstance().onCompileBegin(sectionPos);
		} catch (Throwable t) {
			tripFallback("beginSectionCompile", t);
		}
	}

	public void endSectionCompile(SectionPos sectionPos, SectionCompiler.Results results) {
		try {
			ButterDiagnostics.getInstance().recordSectionCompiled();
			if (!fallbackTripped.get() && com.butter.api.vulkan.ButterVulkanApi.isShaderBackendActive()) {
				ButterVertexEncoder.getInstance().encodeCompiledSection(sectionPos, results);
			}
			if (sectionPos != null) {
				long sectionNode = sectionPos.asLong();
				if (!isFullMesherEnabled()) {
					AsyncTranslucencySorter sorter = AsyncTranslucencySorter.getInstance();
					if (sorter.isEnabled()) {
						sorter.invalidateSection(sectionNode);
					}
				}
			}
			ChunkMeshBufferPool.getInstance().onCompileEnd(sectionPos);
		} catch (Throwable t) {
			tripFallback("endSectionCompile", t);
		}
	}

	public void cleanupThreadContext() {
		SectionBiomeLightCache.endThreadSlice();
		ConnectedFaceOcclusionCuller.getInstance().endSection();
		PrimitiveCubeAoMesher.getInstance().endSection();
		BelowFeetSelectiveMesher.getInstance().endSection();
	}

	public boolean shouldSkipBlock(BlockAndTintGetter getter, BlockPos pos, BlockState state) {
		if (fallbackTripped.get()) {
			return false;
		}
		return BelowFeetSelectiveMesher.getInstance().shouldSkipBlockBelowFeet(getter, pos, state);
	}

	public boolean shouldOmitFace(
		BlockAndTintGetter getter,
		BlockState state,
		Direction direction,
		BlockPos neighborPos
	) {
		if (fallbackTripped.get()) {
			return false;
		}
		return ConnectedFaceOcclusionCuller.getInstance().shouldOmitFace(getter, state, direction, neighborPos);
	}

	public void reset() {
		fallbackTripped.set(false);
		PrimitiveCubeAoMesher.getInstance().reset();
		BelowFeetSelectiveMesher.getInstance().reset();
		ConnectedFaceOcclusionCuller.getInstance().reset();
		ButterVertexEncoder.getInstance().reset();
		threadScratch.get().releaseSectionReferences();
	}

	public void tripFallback(String stage, Throwable error) {
		if (fallbackTripped.compareAndSet(false, true)) {
			ButterDiagnostics.getInstance().recordFallback();
			ButterClientMod.LOGGER.warn(
				"[Butter] ButterTerrainMesher tripped safe fallback at {}: {}",
				stage,
				error != null ? error.getMessage() : "unknown error",
				error
			);
		}
	}

	private static final class MesherScratch {
		private final ButterSectionSlice slice = new ButterSectionSlice();
		private final BlockPos.MutableBlockPos scratchPos = new BlockPos.MutableBlockPos();
		private final ArrayList<BlockStateModelPart> parts = new ArrayList<>(8);
		private final QuadInstance quadInstance = new QuadInstance();
		/** Simplified (distant) meshing: per-block collision flags, solid 2x1x2 cells, quad shapes. */
		private final boolean[] lodEligible = new boolean[16 * 16 * 16];
		private final boolean[] lodCellSolid = new boolean[16 * 8 * 8];
		private final TextureAtlasSprite[] lodSeenSprites = new TextureAtlasSprite[4];
		private final java.util.IdentityHashMap<BakedQuad, BakedQuad[]> lodQuadShapes = new java.util.IdentityHashMap<>();
		private static final BakedQuad[] NO_SHAPE = new BakedQuad[0];

		private BakedQuad[] simplifiedQuads(BakedQuad quad) {
			BakedQuad[] shaped = lodQuadShapes.get(quad);
			if (shaped == null) {
				if (lodQuadShapes.size() > 65_536) {
					lodQuadShapes.clear();
				}
				shaped = buildSimplifiedQuads(quad);
				lodQuadShapes.put(quad, shaped != null ? shaped : NO_SHAPE);
			}
			return shaped == null || shaped.length == 0 ? null : shaped;
		}
		private final RandomSource random = RandomSource.createThreadLocalInstance();
		private final BlockModelLighter fallbackLighter = new BlockModelLighter();
		private final BufferBuilder[] layerBuilders = new BufferBuilder[LAYER_COUNT];
		private final ObjectOpenHashSet<Identifier> animatedSprites = new ObjectOpenHashSet<>(8);

		private SectionBufferBuilderPack activePack;
		private FluidRenderer fluidRenderer;
		private FluidStateModelSet lastFluidModels;
		private ModelBlockRenderer customBlockRenderer;
		/** FRAPI renderer bound to this thread's builders; null when no FRAPI renderer is active. */
		private FrapiTerrainBridge.Context frapi;
		private boolean frapiResolved = false;
		private BlockColors lastBlockColors;
		private boolean lastAoSetting = true;
		private boolean customQuadForceSolid = false;
		/** False once something was meshed whose look may depend on more than the section's blocks. */
		private boolean storable = true;
		private boolean lighterCacheEnabled = false;
		private long localCustomQuads = 0L;

		private final FluidRenderer.Output fluidOutput = new FluidRenderer.Output() {
			@Override
			public VertexConsumer getBuilder(ChunkSectionLayer layer) {
				return getOrBeginLayer(layer);
			}
		};

		private final BlockQuadOutput customQuadOutput = (x, y, z, quad, instance) -> {
			ChunkSectionLayer layer = customQuadForceSolid ? ChunkSectionLayer.SOLID : quad.materialInfo().layer();
			BufferBuilder builder = getOrBeginLayer(layer);
			builder.putBlockBakedQuad(x, y, z, quad, instance);
			recordQuadSprite(quad);
			localCustomQuads++;
		};

		private long emitThroughFrapi(
			FrapiTerrainBridge.Context context,
			int lx,
			int ly,
			int lz,
			ButterSectionSlice level,
			int rowIdx,
			BlockPos pos,
			BlockState state,
			BlockStateModel model,
			long seed
		) {
			long emitted = context.tesselate(lx, ly, lz, level, rowIdx, pos, state, model, seed);
			localCustomQuads += emitted;
			return emitted;
		}

		private void recordAnimatedSprite(TextureAtlasSprite sprite) {
			if (sprite.contents() != null) {
				animatedSprites.add(sprite.contents().name());
			}
		}

		private void recordQuadSprite(BakedQuad quad) {
			if (quad == null || quad.materialInfo() == null) {
				return;
			}
			TextureAtlasSprite sprite = quad.materialInfo().sprite();
			if (sprite != null && sprite.isAnimated() && sprite.contents() != null) {
				animatedSprites.add(sprite.contents().name());
			}
		}

		/** A fluid drawn by a mod may look at anything. */
		private void noteFluid(FluidState fluid) {
			if (storable && (FluidRenderingRegistry.getOverride(fluid.getType()) != null
				|| !fluid.getType().getClass().getName().startsWith("net.minecraft."))) {
				storable = false;
			}
		}

		private void recordFluidSprites(FluidModel fluidModel) {
			if (fluidModel == null) {
				return;
			}
			if (fluidModel.stillMaterial() != null) {
				TextureAtlasSprite s = fluidModel.stillMaterial().sprite();
				if (s != null && s.isAnimated() && s.contents() != null) {
					animatedSprites.add(s.contents().name());
				}
			}
			if (fluidModel.flowingMaterial() != null) {
				TextureAtlasSprite s = fluidModel.flowingMaterial().sprite();
				if (s != null && s.isAnimated() && s.contents() != null) {
					animatedSprites.add(s.contents().name());
				}
			}
			if (fluidModel.overlayMaterial() != null) {
				TextureAtlasSprite s = fluidModel.overlayMaterial().sprite();
				if (s != null && s.isAnimated() && s.contents() != null) {
					animatedSprites.add(s.contents().name());
				}
			}
		}

		private void ensureLighterCacheEnabled() {
			if (!this.lighterCacheEnabled) {
				BlockModelLighter.enableCaching();
				this.lighterCacheEnabled = true;
			}
		}

		private void resetSectionBuilders(
			SectionBufferBuilderPack pack,
			boolean ambientOcclusion,
			BlockStateModelSet blockModels,
			FluidStateModelSet fluidModels,
			BlockColors blockColors
		) {
			this.activePack = pack;
			for (int i = 0; i < LAYER_COUNT; i++) {
				this.layerBuilders[i] = null;
			}
			this.lighterCacheEnabled = false;
			this.localCustomQuads = 0L;
			this.animatedSprites.clear();
			if (this.fluidRenderer == null || this.lastFluidModels != fluidModels) {
				this.fluidRenderer = new FluidRenderer(fluidModels);
				((PositionRing.User) this.fluidRenderer).butter$reusePositions();
				this.lastFluidModels = fluidModels;
			}
			if (this.customBlockRenderer == null
				|| this.lastBlockColors != blockColors
				|| this.lastAoSetting != ambientOcclusion) {
				this.customBlockRenderer = new ModelBlockRenderer(ambientOcclusion, true, blockColors);
				this.lastBlockColors = blockColors;
				this.lastAoSetting = ambientOcclusion;
				this.frapiResolved = false;
			}
			boolean wantFastLane = com.butter.config.ButterConfigManager.get().vulkanChunk.frapiButterLighting;
			if (this.frapi != null && this.frapi.hasFastLane() != wantFastLane) {
				this.frapiResolved = false; // option toggled: rebuild the context
			}
			if (!this.frapiResolved) {
				this.frapi = FrapiTerrainBridge.createContext(
					ambientOcclusion,
					blockColors,
					this::getOrBeginLayer,
					this::recordAnimatedSprite,
					wantFastLane
				);
				this.frapiResolved = true;
			}
			if (this.frapi != null) {
				this.frapi.beginSection();
			}
		}

		private BufferBuilder getOrBeginLayer(ChunkSectionLayer layer) {
			int idx = layer.ordinal();
			BufferBuilder builder = layerBuilders[idx];
			if (builder == null) {
				builder = new BufferBuilder(activePack.buffer(layer), PrimitiveTopology.QUADS, layer.vertexFormat());
				layerBuilders[idx] = builder;
			}
			return builder;
		}

		private void releaseSectionReferences() {
			for (int i = 0; i < LAYER_COUNT; i++) {
				layerBuilders[i] = null;
			}
			activePack = null;
			parts.clear();
			animatedSprites.clear();
			slice.clear();
		}
	}
}
