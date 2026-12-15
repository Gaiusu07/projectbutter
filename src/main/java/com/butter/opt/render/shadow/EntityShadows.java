package com.butter.opt.render.shadow;

import com.butter.config.ButterConfigManager;
import com.butter.opt.modpack.ModCompatDetector;
import com.butter.opt.render.direct.DirectVertexWriter;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexConsumer;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.Lightmap;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.ShadowFeatureRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;

/**
 * Entity shadows.
 *
 * <p>Drawing (Sodium's {@code ShadowFeatureRendererMixin}): each shadow piece is one quad written
 * straight into the buffer instead of four vanilla vertex calls with a vector allocated per vertex.
 *
 * <p>Extraction (as Polydium's {@code EntityShadowBlockCache}): every frame, every entity with a
 * shadow looks up the block under each of the few positions its shadow covers, that block's
 * shapes and the light there. Those answers are the same for every entity on the same spot and
 * change at most once per game tick, so they are kept per position for one tick (50 ms) and shared;
 * only the fade with height, which depends on the entity, is computed per entity. Skipped when
 * Polydium is installed, since it already does this.
 */
public final class EntityShadows {
	private static final long CACHE_NANOS = 50_000_000L;
	private static final int FULL_BRIGHT = 15728880;
	private static final Entry NONE = new Entry(null, 0);
	private static final boolean POLYDIUM = FabricLoader.getInstance().isModLoaded("polydium");

	private static final Long2ObjectOpenHashMap<Entry> CACHE = new Long2ObjectOpenHashMap<>();
	private static final BlockPos.MutableBlockPos BELOW = new BlockPos.MutableBlockPos();
	private static final Vector3f SCRATCH = new Vector3f();
	private static WeakReference<Level> cacheLevel = new WeakReference<>(null);
	private static long cacheStart;

	static final LongAdder LOOKUPS = new LongAdder();
	static final LongAdder HITS = new LongAdder();
	static final LongAdder PIECES_DIRECT = new LongAdder();

	private EntityShadows() {
	}

	private record Entry(VoxelShape shape, int brightness) {
	}

	public static boolean isEnabled() {
		return ButterConfigManager.get().modpackEntities.optimizedEntityShadows;
	}

	/** True when Butter's block cache runs (off when Polydium already caches the same thing). */
	public static boolean isCacheActive() {
		return isEnabled() && !(POLYDIUM && ModCompatDetector.getInstance().isDuplicateAvoidanceActive());
	}

	/**
	 * Vanilla's {@code EntityRenderer.extractShadowPiece} with the block and light lookups shared;
	 * returns false when vanilla must run instead (off the render thread, or cache off).
	 */
	public static boolean extractPiece(EntityRenderState state, Level level, float pow, BlockPos.MutableBlockPos pos, ChunkAccess chunk) {
		if (!isCacheActive() || !RenderSystem.isOnRenderThread()) {
			return false;
		}
		long now = System.nanoTime();
		if (cacheLevel.get() != level || now - cacheStart > CACHE_NANOS) {
			CACHE.clear();
			cacheLevel = new WeakReference<>(level);
			cacheStart = now;
		}
		LOOKUPS.increment();
		long key = pos.asLong();
		Entry entry = CACHE.get(key);
		if (entry == null) {
			entry = compute(level, pos, chunk);
			CACHE.put(key, entry);
		} else {
			HITS.increment();
		}
		if (entry == NONE) {
			return true;
		}
		float powerAtDepth = pow - (float) (state.y - pos.getY()) * 0.5f;
		float alpha = Mth.clamp(powerAtDepth * 0.5f * Lightmap.getBrightness(level.dimensionType(), entry.brightness()), 0.0f, 1.0f);
		float relativeX = (float) (pos.getX() - state.x);
		float relativeY = (float) (pos.getY() - state.y);
		float relativeZ = (float) (pos.getZ() - state.z);
		state.shadowPieces.add(new EntityRenderState.ShadowPiece(relativeX, relativeY, relativeZ, entry.shape(), alpha));
		return true;
	}

	/** The same tests, in the same order, as vanilla. */
	private static Entry compute(Level level, BlockPos pos, ChunkAccess chunk) {
		BELOW.set(pos.getX(), pos.getY() - 1, pos.getZ());
		BlockState below = chunk.getBlockState(BELOW);
		if (below.getRenderShape() == RenderShape.INVISIBLE) {
			return NONE;
		}
		int brightness = level.getMaxLocalRawBrightness(pos);
		if (brightness <= 3) {
			return NONE;
		}
		if (!below.isCollisionShapeFullBlock(chunk, BELOW)) {
			return NONE;
		}
		VoxelShape shape = below.getShape(chunk, BELOW);
		if (shape.isEmpty()) {
			return NONE;
		}
		return new Entry(shape, brightness);
	}

	/**
	 * Vanilla's {@code ShadowFeatureRenderer.prepare}, written straight into the buffer; returns
	 * false when the consumer needs vanilla's vertex calls.
	 */
	public static boolean prepare(ShadowFeatureRenderer.Submit submit, VertexConsumer consumer) {
		if (!isEnabled() || !DirectVertexWriter.isEnabled()) {
			return false;
		}
		List<EntityRenderState.ShadowPiece> pieces = submit.pieces();
		int count = pieces.size();
		if (count == 0) {
			return true;
		}
		DirectVertexWriter.Layout layout = DirectVertexWriter.ENTITY;
		long ptr = DirectVertexWriter.begin(consumer, layout, count * 4);
		if (ptr == 0L) {
			return false;
		}
		Matrix4fc pose = submit.pose();
		float radius = submit.radius();
		Vector3f scratch = RenderSystem.isOnRenderThread() ? SCRATCH : new Vector3f();
		for (int i = 0; i < count; i++) {
			EntityRenderState.ShadowPiece piece = pieces.get(i);
			AABB bounds = piece.shapeBelow().bounds();
			float x0 = piece.relativeX() + (float) bounds.minX;
			float x1 = piece.relativeX() + (float) bounds.maxX;
			float y0 = piece.relativeY() + (float) bounds.minY;
			float z0 = piece.relativeZ() + (float) bounds.minZ;
			float z1 = piece.relativeZ() + (float) bounds.maxZ;
			float u0 = -x0 / 2.0f / radius + 0.5f;
			float u1 = -x1 / 2.0f / radius + 0.5f;
			float v0 = -z0 / 2.0f / radius + 0.5f;
			float v1 = -z1 / 2.0f / radius + 0.5f;
			int color = net.minecraft.util.ARGB.white(piece.alpha());
			ptr = vertex(ptr, layout, pose, scratch, color, x0, y0, z0, u0, v0);
			ptr = vertex(ptr, layout, pose, scratch, color, x0, y0, z1, u0, v1);
			ptr = vertex(ptr, layout, pose, scratch, color, x1, y0, z1, u1, v1);
			ptr = vertex(ptr, layout, pose, scratch, color, x1, y0, z0, u1, v0);
		}
		PIECES_DIRECT.add(count);
		return true;
	}

	private static long vertex(long ptr, DirectVertexWriter.Layout layout, Matrix4fc pose, Vector3f scratch,
		int color, float x, float y, float z, float u, float v) {
		pose.transformPosition(x, y, z, scratch);
		int[] o = layout.offsets;
		DirectVertexWriter.putPosition(ptr + o[0], scratch.x(), scratch.y(), scratch.z());
		DirectVertexWriter.putColor(ptr + o[1], color);
		DirectVertexWriter.putUv(ptr + o[2], u, v);
		DirectVertexWriter.putPacked(ptr + o[3], OverlayTexture.NO_OVERLAY);
		DirectVertexWriter.putPacked(ptr + o[4], FULL_BRIGHT);
		DirectVertexWriter.putNormal(ptr + o[5], 0.0f, 1.0f, 0.0f);
		return ptr + layout.size;
	}

	public static long[] counters() {
		return new long[] {LOOKUPS.sum(), HITS.sum(), PIECES_DIRECT.sum()};
	}

	public static String statsText(long[] start, int frames) {
		if (!isEnabled()) {
			return "Sombras de entidade -> otimização desligada" + System.lineSeparator();
		}
		long[] now = counters();
		long lookups = now[0] - start[0];
		long hits = now[1] - start[1];
		long direct = now[2] - start[2];
		double perFrame = frames > 0 ? 1.0 / frames : 0.0;
		String cache = isCacheActive()
			? String.format(java.util.Locale.ROOT, "%.0f consultas de bloco por frame, %.0f%% reaproveitadas", lookups * perFrame, lookups > 0 ? 100.0 * hits / lookups : 0.0)
			: (POLYDIUM ? "cache de blocos a cargo do Polydium" : "cache de blocos desligado");
		return String.format(java.util.Locale.ROOT, "Sombras de entidade -> %s | %.0f pedaços por frame gravados direto%n", cache, direct * perFrame);
	}
}
