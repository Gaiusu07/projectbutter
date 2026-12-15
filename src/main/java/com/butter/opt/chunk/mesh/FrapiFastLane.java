package com.butter.opt.chunk.mesh;

import com.butter.opt.chunk.ConnectedFaceOcclusionCuller;
import com.butter.opt.chunk.PrimitiveCubeAoMesher;
import com.mojang.blaze3d.vertex.QuadInstance;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableQuadView;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadTransform;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.ShadeMode;
import net.fabricmc.fabric.api.client.renderer.v1.model.FabricBlockStateModel;
import net.fabricmc.fabric.api.client.renderer.v1.render.ExtraLightCoordsUtil;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.FaceInfo;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockModelLighter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Butter's own lane for quads that mods emit through the Fabric Renderer API, in the spirit of
 * Sodium's {@code BlockRenderer} (which lights and buffers every FRAPI quad itself).
 *
 * <p>Installed between a model's own transforms and the FRAPI renderer's (Indigo) in the emitter's
 * transform stack, it sees each quad after the model shaped it (Slabbed's offsets, connected
 * textures) and before Indigo lights it. Quads it can reproduce exactly — full outer cube faces in
 * vanilla's vertex order, not emissive, vanilla shading — are culled with Butter's rules (vanilla's
 * plus connected-face occlusion), lit with Butter's slice-backed AO and written directly; Indigo
 * never sees them. Everything else (offset, sloped, partial, emissive or enhanced-shade quads)
 * passes through to Indigo unchanged, so its look never depends on this lane.
 */
public final class FrapiFastLane implements QuadTransform {
	private static final float EPS = 1.0e-4f;
	private static final Direction[] DIRECTIONS = Direction.values();
	/** Vanilla's vertex positions for each full outer face, in FaceBakery order: [face][vertex * 3 + axis]. */
	private static final float[][] CANONICAL = buildCanonical();

	static final LongAdder BUTTER_QUADS = new LongAdder();
	static final LongAdder INDIGO_QUADS = new LongAdder();
	static final LongAdder CULLED_QUADS = new LongAdder();
	static final LongAdder EXTRA_CULLED = new LongAdder();
	static final LongAdder BLOCKS = new LongAdder();
	static final LongAdder BLOCK_NANOS = new LongAdder();

	private final Vector3f[] adapterPositions = {new Vector3f(), new Vector3f(), new Vector3f(), new Vector3f()};
	/** Lighting stand-ins sharing {@link #adapterPositions}: [face][shade override, 6 = none]. */
	private final BakedQuad[][] adapters = new BakedQuad[6][7];
	private final QuadInstance instance = new QuadInstance();
	private final BlockModelLighter lighter = new BlockModelLighter();
	private final PrimitiveCubeAoMesher aoMesher = PrimitiveCubeAoMesher.getInstance();
	private final ConnectedFaceOcclusionCuller faceCuller = ConnectedFaceOcclusionCuller.getInstance();
	private final InterceptModel interceptor = new InterceptModel(this);
	private final Consumer<MutableQuadView> sink;
	private final BlockColors blockColors;
	private final boolean globalAo;

	private ButterSectionSlice slice;
	private BlockPos pos;
	private BlockState state;
	private int rowIdx;
	private float offX;
	private float offY;
	private float offZ;
	private boolean defaultAo;
	private int cullChecked;
	private int cullMask;
	private int extraMask;
	private List<BlockTintSource> tintSources;
	private boolean tintSourcesResolved;
	private int lastTintIdx;
	private int lastTintValue;

	long butterQuads;
	long indigoQuads;
	long culledQuads;
	long extraCulled;

	FrapiFastLane(boolean globalAo, BlockColors blockColors, Consumer<MutableQuadView> sink) {
		this.globalAo = globalAo;
		this.blockColors = blockColors;
		this.sink = sink;
	}

	/** Prepares the lane for one block and returns the model to hand to the FRAPI renderer. */
	BlockStateModel begin(
		ButterSectionSlice slice,
		int rowIdx,
		BlockPos pos,
		BlockState state,
		BlockStateModel model,
		int localX,
		int localY,
		int localZ
	) {
		this.slice = slice;
		this.rowIdx = rowIdx;
		this.pos = pos;
		this.state = state;
		float ox = localX;
		float oy = localY;
		float oz = localZ;
		if (state.hasOffsetFunction()) {
			Vec3 offset = state.getOffset(pos);
			ox += (float) offset.x;
			oy += (float) offset.y;
			oz += (float) offset.z;
		}
		this.offX = ox;
		this.offY = oy;
		this.offZ = oz;
		this.defaultAo = globalAo && state.getLightEmission() == 0;
		this.cullChecked = 0;
		this.cullMask = 0;
		this.extraMask = 0;
		this.tintSources = null;
		this.tintSourcesResolved = false;
		this.lastTintIdx = -2;
		this.lastTintValue = -1;
		interceptor.delegate = model;
		return interceptor;
	}

	void end() {
		interceptor.delegate = null;
		slice = null;
		pos = null;
		state = null;
		tintSources = null;
	}

	/** Adds this thread's counts to the totals and clears them. */
	void flush(long blocks, long nanos) {
		if (butterQuads != 0L) BUTTER_QUADS.add(butterQuads);
		if (indigoQuads != 0L) INDIGO_QUADS.add(indigoQuads);
		if (culledQuads != 0L) CULLED_QUADS.add(culledQuads);
		if (extraCulled != 0L) EXTRA_CULLED.add(extraCulled);
		if (blocks != 0L) BLOCKS.add(blocks);
		if (nanos != 0L) BLOCK_NANOS.add(nanos);
		butterQuads = 0L;
		indigoQuads = 0L;
		culledQuads = 0L;
		extraCulled = 0L;
	}

	@Override
	public boolean transform(MutableQuadView quad) {
		Direction face = quad.lightFace();
		Direction cullFace = quad.cullFace();
		if (face == null
			|| quad.emissive()
			|| quad.shadeMode() != ShadeMode.VANILLA
			|| (cullFace != null && cullFace != face)
			|| !isCanonicalFullFace(quad, face.ordinal())) {
			indigoQuads++;
			return true;
		}

		if (cullFace != null && isCulled(cullFace)) {
			culledQuads++;
			if ((extraMask & (1 << cullFace.ordinal())) != 0) {
				extraCulled++;
			}
			return false;
		}

		BakedQuad adapter = adapter(face, quad.shadeDirectionOverride());
		for (int i = 0; i < 4; i++) {
			adapterPositions[i].set(quad.x(i), quad.y(i), quad.z(i));
		}
		if (!aoMesher.usesFastAo(slice, adapter)) {
			indigoQuads++;
			return true;
		}
		boolean ao = globalAo && quad.ambientOcclusion().orElse(defaultAo);
		aoMesher.computeQuadLighting(slice, pos, rowIdx, state, adapter, ao, lighter, instance);

		for (int i = 0; i < 4; i++) {
			int base = quad.color(i);
			int lit = ARGB.multiply(base, instance.getColor(i));
			quad.color(i, (base & 0xFF000000) | (lit & 0x00FFFFFF));
			quad.lightmap(i, ExtraLightCoordsUtil.smoothMax(quad.lightmap(i), instance.getLightCoords(i)));
		}
		int tintIdx = quad.tintIndex();
		if (tintIdx != -1) {
			quad.multiplyColor(tint(tintIdx));
		}
		quad.translate(offX, offY, offZ);
		sink.accept(quad);
		butterQuads++;
		return false;
	}

	/** Vanilla's neighbor rule plus Butter's connected-face occlusion, cached per block and face. */
	private boolean isCulled(Direction dir) {
		int d = dir.ordinal();
		int bit = 1 << d;
		if ((cullChecked & bit) == 0) {
			cullChecked |= bit;
			BlockState neighbor = slice.blockStates[rowIdx + ButterSectionSlice.NEIGHBOR_STRIDES[d]];
			if (neighbor != null && (!Block.shouldRenderFace(state, neighbor, dir)
				|| com.butter.opt.chunk.LeafFaceCulling.smartHidden(slice, rowIdx, state, neighbor, d))) {
				cullMask |= bit;
			} else if (faceCuller.shouldOmitFaceFast(slice, rowIdx, state, d)) {
				cullMask |= bit;
				extraMask |= bit;
			}
		}
		return (cullMask & bit) != 0;
	}

	private int tint(int tintIdx) {
		if (tintIdx == lastTintIdx) {
			return lastTintValue;
		}
		if (!tintSourcesResolved) {
			tintSources = blockColors.getTintSources(state);
			tintSourcesResolved = true;
		}
		int value = -1;
		if (tintSources != null && tintIdx >= 0 && tintIdx < tintSources.size()) {
			BlockTintSource source = tintSources.get(tintIdx);
			if (source != null) {
				value = source.colorInWorld(state, slice, pos);
			}
		}
		lastTintIdx = tintIdx;
		lastTintValue = value;
		return value;
	}

	private BakedQuad adapter(Direction face, Direction shadeOverride) {
		int f = face.ordinal();
		int s = shadeOverride != null ? shadeOverride.ordinal() : 6;
		BakedQuad quad = adapters[f][s];
		if (quad == null) {
			BakedQuad.MaterialInfo info = new BakedQuad.MaterialInfo(null, null, null, null, null, -1, shadeOverride, 0);
			quad = new BakedQuad(
				adapterPositions[0], adapterPositions[1], adapterPositions[2], adapterPositions[3],
				0L, 0L, 0L, 0L, face, info
			);
			adapters[f][s] = quad;
		}
		return quad;
	}

	private static boolean isCanonicalFullFace(MutableQuadView quad, int face) {
		float[] c = CANONICAL[face];
		for (int i = 0; i < 4; i++) {
			int k = i * 3;
			if (Math.abs(quad.x(i) - c[k]) > EPS
				|| Math.abs(quad.y(i) - c[k + 1]) > EPS
				|| Math.abs(quad.z(i) - c[k + 2]) > EPS) {
				return false;
			}
		}
		return true;
	}

	private static float[][] buildCanonical() {
		Vector3f min = new Vector3f(0.0f, 0.0f, 0.0f);
		Vector3f max = new Vector3f(1.0f, 1.0f, 1.0f);
		float[][] out = new float[6][12];
		for (Direction dir : DIRECTIONS) {
			FaceInfo info = FaceInfo.fromFacing(dir);
			for (int i = 0; i < 4; i++) {
				Vector3f p = info.getVertexInfo(i).select(min, max);
				out[dir.ordinal()][i * 3] = p.x();
				out[dir.ordinal()][i * 3 + 1] = p.y();
				out[dir.ordinal()][i * 3 + 2] = p.z();
			}
		}
		return out;
	}

	public static String statsText(Snapshot d) {
		long total = d.butterQuads + d.indigoQuads;
		double share = total > 0 ? 100.0 * d.butterQuads / total : 0.0;
		double perBlockUs = d.blocks > 0 ? d.nanos / 1e3 / d.blocks : 0.0;
		return String.format(Locale.ROOT,
			"Blocos de mods (FRAPI) -> %d blocos, %.1f µs por bloco nas workers | quads: %d pelo Butter, %d pelo Indigo (%.1f%% pelo Butter) | faces cortadas: %d (%d só pela oclusão de faces conectadas)%n",
			d.blocks, perBlockUs, d.butterQuads, d.indigoQuads, share, d.culledQuads, d.extraCulled);
	}

	public static Snapshot snapshot() {
		return new Snapshot(BLOCKS.sum(), BLOCK_NANOS.sum(), BUTTER_QUADS.sum(), INDIGO_QUADS.sum(), CULLED_QUADS.sum(), EXTRA_CULLED.sum());
	}

	public record Snapshot(long blocks, long nanos, long butterQuads, long indigoQuads, long culledQuads, long extraCulled) {
		public Snapshot minus(Snapshot start) {
			return new Snapshot(blocks - start.blocks, nanos - start.nanos, butterQuads - start.butterQuads,
				indigoQuads - start.indigoQuads, culledQuads - start.culledQuads, extraCulled - start.extraCulled);
		}
	}

	/**
	 * Wraps the block's model for the FRAPI renderer: pushes the lane onto the emitter before the
	 * model emits, so it runs after the model's own transforms and before the renderer's.
	 */
	private static final class InterceptModel implements BlockStateModel, FabricBlockStateModel {
		private final QuadTransform lane;
		private BlockStateModel delegate;

		private InterceptModel(QuadTransform lane) {
			this.lane = lane;
		}

		@Override
		public void emitQuads(
			QuadEmitter emitter,
			BlockAndTintGetter level,
			BlockPos pos,
			BlockState state,
			RandomSource random,
			Predicate<Direction> cullTest
		) {
			emitter.pushTransform(lane);
			try {
				((FabricBlockStateModel) delegate).emitQuads(emitter, level, pos, state, random, cullTest);
			} finally {
				emitter.popTransform();
			}
		}

		@Override
		public Object createGeometryKey(BlockAndTintGetter level, BlockPos pos, BlockState state, RandomSource random) {
			return ((FabricBlockStateModel) delegate).createGeometryKey(level, pos, state, random);
		}

		@Override
		public Material.Baked particleMaterial(BlockAndTintGetter level, BlockPos pos, BlockState state) {
			return ((FabricBlockStateModel) delegate).particleMaterial(level, pos, state);
		}

		@Override
		public int materialFlags(BlockAndTintGetter level, BlockPos pos, BlockState state, RandomSource random) {
			return ((FabricBlockStateModel) delegate).materialFlags(level, pos, state, random);
		}

		@Override
		public boolean hasMaterialFlag(BlockAndTintGetter level, BlockPos pos, BlockState state, RandomSource random, int flag) {
			return ((FabricBlockStateModel) delegate).hasMaterialFlag(level, pos, state, random, flag);
		}

		@Override
		public void collectParts(RandomSource random, List<BlockStateModelPart> parts) {
			delegate.collectParts(random, parts);
		}

		@Override
		public Material.Baked particleMaterial() {
			return delegate.particleMaterial();
		}

		@Override
		public int materialFlags() {
			return delegate.materialFlags();
		}
	}
}
