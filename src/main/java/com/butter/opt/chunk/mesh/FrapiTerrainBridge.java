package com.butter.opt.chunk.mesh;

import com.butter.core.ButterClientMod;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.renderer.v1.Renderer;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableQuadView;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.fabricmc.fabric.api.client.renderer.v1.model.FabricBlockStateModel;
import net.fabricmc.fabric.api.client.renderer.v1.model.FabricBlockStateModelPart;
import net.fabricmc.fabric.api.client.renderer.v1.render.AltModelBlockRenderer;
import net.fabricmc.fabric.api.client.renderer.v1.sprite.FabricTextureAtlas;
import net.fabricmc.fabric.api.client.renderer.v1.sprite.SpriteFinder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;

import java.lang.reflect.Method;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Routes blocks whose models produce geometry through the Fabric Renderer API ({@code emitQuads})
 * to the active FRAPI renderer, exactly as Fabric API does for vanilla's {@code SectionCompiler}.
 *
 * <p>Butter's mesher reads static quads through {@code collectParts}, which is all a vanilla model
 * has. Models (or parts) from mods that override {@code emitQuads} — connected textures, emissive
 * overlays, dynamic geometry — only produce their real output through FRAPI, so those blocks are
 * meshed here. The check is cached per class.
 */
final class FrapiTerrainBridge {
	private static final ClassValue<Boolean> MODEL_EMITS = new ClassValue<>() {
		@Override
		protected Boolean computeValue(Class<?> type) {
			return overrides(type, FabricBlockStateModel.class, "emitQuads",
				QuadEmitter.class, BlockAndTintGetter.class, BlockPos.class, BlockState.class, RandomSource.class, Predicate.class);
		}
	};
	private static final ClassValue<Boolean> PART_EMITS = new ClassValue<>() {
		@Override
		protected Boolean computeValue(Class<?> type) {
			return overrides(type, FabricBlockStateModelPart.class, "emitQuads", QuadEmitter.class, Predicate.class);
		}
	};

	private static volatile TextureAtlas cachedAtlas;
	private static volatile SpriteFinder cachedSpriteFinder;

	private FrapiTerrainBridge() {
	}

	/**
	 * Whether {@code type} replaces the default {@code emitQuads}. Vanilla classes count as not
	 * overriding: Fabric API's own mixins add forwarding {@code emitQuads} to them, which only
	 * re-emit the parts Butter already reads (custom parts inside them are checked separately).
	 */
	private static boolean overrides(Class<?> type, Class<?> defaultOwner, String name, Class<?>... params) {
		try {
			Method method = type.getMethod(name, params);
			Class<?> declaring = method.getDeclaringClass();
			boolean custom = declaring != defaultOwner && !declaring.getName().startsWith("net.minecraft.");
			if (custom) {
				// Once per class (ClassValue caches it): shows which mods' models take the FRAPI path.
				ButterClientMod.LOGGER.info("[Butter] FRAPI terrain path for {} (emitQuads from {})", type.getName(), declaring.getName());
			}
			return custom;
		} catch (Throwable t) {
			return false;
		}
	}

	static boolean modelEmitsCustomQuads(BlockStateModel model) {
		return MODEL_EMITS.get(model.getClass());
	}

	static boolean partsEmitCustomQuads(List<BlockStateModelPart> parts) {
		for (int i = 0, n = parts.size(); i < n; i++) {
			BlockStateModelPart part = parts.get(i);
			if (part != null && PART_EMITS.get(part.getClass())) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Creates a per-thread context bound to the active FRAPI renderer, or {@code null} when no
	 * renderer is registered.
	 */
	static Context createContext(
		boolean ambientOcclusion,
		BlockColors blockColors,
		Function<ChunkSectionLayer, VertexConsumer> layerOutput,
		Consumer<TextureAtlasSprite> spriteSink,
		boolean fastLaneEnabled
	) {
		try {
			Renderer renderer = Renderer.get();
			if (renderer == null) {
				return null;
			}
			return new Context(renderer, ambientOcclusion, blockColors, layerOutput, spriteSink, fastLaneEnabled);
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Fabric Renderer API unavailable; custom-emitting models use the static path.", t);
			return null;
		}
	}

	/** Block-atlas sprite finder, resolved lazily; null when unavailable. */
	private static SpriteFinder spriteFinder() {
		try {
			Minecraft mc = Minecraft.getInstance();
			if (mc == null) {
				return null;
			}
			AbstractTexture texture = mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
			if (!(texture instanceof TextureAtlas atlas)) {
				return null;
			}
			if (atlas != cachedAtlas) {
				cachedSpriteFinder = ((FabricTextureAtlas) atlas).spriteFinder();
				cachedAtlas = atlas;
			}
			return cachedSpriteFinder;
		} catch (Throwable t) {
			return null;
		}
	}

	static final class Context {
		final boolean ambientOcclusion;
		final BlockColors blockColors;
		private final AltModelBlockRenderer renderer;
		private final QuadEmitter emitter;
		private final Function<ChunkSectionLayer, VertexConsumer> layerOutput;
		private final Consumer<TextureAtlasSprite> spriteSink;
		private long emittedQuads = 0L;
		private SpriteFinder sectionSpriteFinder;
		/** Butter's own culling and lighting for plain cube faces; null when off in the config. */
		private final FrapiFastLane fastLane;
		private long laneBlocks = 0L;
		private long laneNanos = 0L;

		/** Call once per section: re-resolves the atlas sprite finder (it changes on resource reload). */
		void beginSection() {
			sectionSpriteFinder = spriteFinder();
		}

		private Context(
			Renderer frapi,
			boolean ambientOcclusion,
			BlockColors blockColors,
			Function<ChunkSectionLayer, VertexConsumer> layerOutput,
			Consumer<TextureAtlasSprite> spriteSink,
			boolean fastLaneEnabled
		) {
			this.ambientOcclusion = ambientOcclusion;
			this.blockColors = blockColors;
			this.layerOutput = layerOutput;
			this.spriteSink = spriteSink;
			// Same arguments Fabric API uses for vanilla's SectionCompiler (cutout leaves on).
			this.renderer = frapi.altModelBlockRenderer(ambientOcclusion, true, blockColors);
			this.emitter = frapi.quadEmitter(this::onQuad);
			this.fastLane = fastLaneEnabled ? new FrapiFastLane(ambientOcclusion, blockColors, this::onQuad) : null;
		}

		boolean hasFastLane() {
			return fastLane != null;
		}

		/** Adds this section's lane counts to the bench totals and clears them. */
		long flushLaneStats() {
			long extra = 0L;
			if (fastLane != null) {
				extra = fastLane.extraCulled;
				fastLane.flush(laneBlocks, laneNanos);
			} else if (laneBlocks != 0L) {
				FrapiFastLane.BLOCKS.add(laneBlocks);
				FrapiFastLane.BLOCK_NANOS.add(laneNanos);
			}
			laneBlocks = 0L;
			laneNanos = 0L;
			return extra;
		}

		private void onQuad(MutableQuadView quad) {
			quad.buffer(OverlayTexture.NO_OVERLAY, layerOutput.apply(quad.chunkLayer()));
			emittedQuads++;
			SpriteFinder finder = sectionSpriteFinder;
			if (finder != null) {
				TextureAtlasSprite sprite = finder.find(quad);
				if (sprite != null && sprite.isAnimated()) {
					spriteSink.accept(sprite);
				}
			}
		}

		/**
		 * Meshes one block through FRAPI. Coordinates are the block's section-local integer
		 * position; the renderer applies the block's model offset itself, as in vanilla.
		 *
		 * @return number of quads emitted
		 */
		long tesselate(
			int localX,
			int localY,
			int localZ,
			ButterSectionSlice level,
			int rowIdx,
			BlockPos pos,
			BlockState state,
			BlockStateModel model,
			long seed
		) {
			long before = emittedQuads;
			long t0 = System.nanoTime();
			if (fastLane == null) {
				renderer.tesselateBlock(emitter, localX, localY, localZ, level, pos, state, model, seed);
			} else {
				BlockStateModel routed = fastLane.begin(level, rowIdx, pos, state, model, localX, localY, localZ);
				try {
					renderer.tesselateBlock(emitter, localX, localY, localZ, level, pos, state, routed, seed);
				} finally {
					fastLane.end();
				}
			}
			laneNanos += System.nanoTime() - t0;
			laneBlocks++;
			return emittedQuads - before;
		}
	}
}
