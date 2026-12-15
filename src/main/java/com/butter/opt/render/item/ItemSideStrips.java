package com.butter.opt.render.item;

import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.mixin.render.ItemModelGeneratorAccessor;
import com.mojang.math.Quadrant;
import it.unimi.dsi.fastutil.ints.IntList;
import net.minecraft.client.renderer.block.dispatch.ModelState;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.cuboid.CuboidFace;
import net.minecraft.client.resources.model.cuboid.FaceBakery;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import net.minecraft.core.Direction;
import org.joml.Vector3f;

import java.util.concurrent.atomic.LongAdder;

/**
 * Side faces of generated (sprite-extruded) item models, as Sodium's
 * {@code ImprovedItemModelBuilder}: vanilla bakes one quad per edge pixel per side, so a 16x16
 * sword carries well over a hundred side quads; here consecutive edge pixels on the same row or
 * column become one quad covering the same area. Every held, dropped, framed or GUI item of that
 * model draws fewer vertices from then on.
 *
 * <p>Which pixels have a side face is decided exactly as vanilla does (every animation frame,
 * through vanilla's own transparency test, so mods that adjust it still apply). Geometry matches
 * vanilla's per-pixel faces; a strip's texture runs pixel for pixel along it, and a single-pixel
 * strip keeps vanilla's exact uvs.
 */
public final class ItemSideStrips {
	private static final float MIN_Z = 7.5f;
	private static final float MAX_Z = 8.5f;
	private static final float INSET = 0.1f;

	static final LongAdder VANILLA_FACES = new LongAdder();
	static final LongAdder MERGED_FACES = new LongAdder();
	static final LongAdder MODELS = new LongAdder();
	private static volatile boolean tripped;

	private ItemSideStrips() {
	}

	public static boolean isEnabled() {
		return !tripped && ButterConfigManager.get().modpackEntities.mergedItemSideFaces;
	}

	/** Returns false (nothing added) when vanilla must bake the side faces. */
	public static boolean bake(QuadCollection.Builder builder, ModelBaker.Interner interner, ModelState state, BakedQuad.MaterialInfo material) {
		try {
			SpriteContents sprite = material.sprite().contents();
			int width = sprite.width();
			int height = sprite.height();
			if (width <= 0 || height <= 0) {
				return false;
			}
			boolean[] up = new boolean[width * height];
			boolean[] down = new boolean[width * height];
			boolean[] left = new boolean[width * height];
			boolean[] right = new boolean[width * height];
			IntList frames = sprite.getUniqueFrames();
			for (int f = 0; f < frames.size(); f++) {
				int frame = frames.getInt(f);
				for (int y = 0; y < height; y++) {
					for (int x = 0; x < width; x++) {
						if (transparent(sprite, frame, x, y, width, height)) {
							continue;
						}
						int i = y * width + x;
						// Same neighbours as vanilla's checkTransition: pixel minus the face direction's step.
						if (transparent(sprite, frame, x, y - 1, width, height)) up[i] = true;
						if (transparent(sprite, frame, x, y + 1, width, height)) down[i] = true;
						if (transparent(sprite, frame, x - 1, y, width, height)) left[i] = true;
						if (transparent(sprite, frame, x + 1, y, width, height)) right[i] = true;
					}
				}
			}
			float xScale = 16.0f / width;
			float yScale = 16.0f / height;
			// Collected first: if anything fails, nothing was added and vanilla bakes the faces.
			java.util.List<BakedQuad> quads = new java.util.ArrayList<>();
			int merged = 0;
			int vanilla = count(up) + count(down) + count(left) + count(right);
			merged += emit(quads, interner, state, material, Direction.UP, ItemStripMerger.merge(up, width, height, true), xScale, yScale);
			merged += emit(quads, interner, state, material, Direction.DOWN, ItemStripMerger.merge(down, width, height, true), xScale, yScale);
			merged += emit(quads, interner, state, material, Direction.EAST, ItemStripMerger.merge(left, width, height, false), xScale, yScale);
			merged += emit(quads, interner, state, material, Direction.WEST, ItemStripMerger.merge(right, width, height, false), xScale, yScale);
			for (BakedQuad quad : quads) {
				builder.addUnculledFace(quad);
			}
			VANILLA_FACES.add(vanilla);
			MERGED_FACES.add(merged);
			MODELS.increment();
			return true;
		} catch (Throwable t) {
			if (!tripped) {
				tripped = true;
				ButterClientMod.LOGGER.warn("[Butter] Merged item side faces disabled after an error; using vanilla item models.", t);
			}
			return false;
		}
	}

	private static boolean transparent(SpriteContents sprite, int frame, int x, int y, int width, int height) {
		return ItemModelGeneratorAccessor.butter$isTransparent(sprite, frame, x, y, width, height);
	}

	private static int count(boolean[] flags) {
		int n = 0;
		for (boolean b : flags) {
			if (b) {
				n++;
			}
		}
		return n;
	}

	/**
	 * Bakes strips of one side. {@code direction} is the face's world direction as vanilla uses it:
	 * UP and DOWN faces run along rows; EAST ("left" in vanilla) and WEST ("right") along columns.
	 */
	private static int emit(java.util.List<BakedQuad> out, ModelBaker.Interner interner, ModelState state, BakedQuad.MaterialInfo material,
		Direction direction, int[] strips, float xScale, float yScale) {
		boolean alongRows = direction == Direction.UP || direction == Direction.DOWN;
		Vector3f from = new Vector3f();
		Vector3f to = new Vector3f();
		for (int s = 0; s < strips.length; s += 3) {
			int anchor = strips[s];
			int min = strips[s + 1];
			int max = strips[s + 2];
			boolean single = min == max;

			// Pixel-space box, as vanilla's per-pixel startX/startY/endX/endY.
			float startX;
			float endX;
			float startY;
			float endY;
			float u0;
			float u1;
			float v0;
			float v1;
			if (alongRows) {
				startX = min;
				endX = max + 1;
				startY = direction == Direction.DOWN ? anchor + 1 : anchor;
				endY = startY;
				u0 = single ? min + INSET : min;
				u1 = single ? min + 1 - INSET : max + 1;
				v0 = anchor + INSET;
				v1 = anchor + 1 - INSET;
			} else {
				startX = direction == Direction.WEST ? anchor + 1 : anchor;
				endX = startX;
				startY = min;
				endY = max + 1;
				u0 = anchor + INSET;
				u1 = anchor + 1 - INSET;
				v0 = single ? min + 1 - INSET : max + 1;
				v1 = single ? min + INSET : min;
			}
			startX *= xScale;
			endX *= xScale;
			startY = 16.0f - startY * yScale;
			endY = 16.0f - endY * yScale;
			if (direction == Direction.UP) {
				from.set(startX, startY, MIN_Z);
				to.set(endX, startY, MAX_Z);
			} else if (direction == Direction.DOWN) {
				from.set(startX, endY, MIN_Z);
				to.set(endX, endY, MAX_Z);
			} else if (direction == Direction.EAST) {
				from.set(startX, startY, MIN_Z);
				to.set(startX, endY, MAX_Z);
			} else {
				from.set(endX, startY, MIN_Z);
				to.set(endX, endY, MAX_Z);
			}
			CuboidFace.UVs uvs = new CuboidFace.UVs(u0 * xScale, v0 * yScale, u1 * xScale, v1 * yScale);
			out.add(FaceBakery.bakeQuad(interner, from, to, uvs, Quadrant.R0, material, direction, state, null));
		}
		return strips.length / 3;
	}

	public static String statsText() {
		long models = MODELS.sum();
		if (!isEnabled() && models == 0) {
			return "Itens gerados -> faixas laterais desligadas" + (tripped ? " (após erro, veja o log)" : "") + System.lineSeparator();
		}
		long vanilla = VANILLA_FACES.sum();
		long merged = MERGED_FACES.sum();
		return String.format(java.util.Locale.ROOT,
			"Itens gerados -> %d modelos com faces laterais em faixas: %d quads laterais em vez de %d (%.0f%% a menos)%n",
			models, merged, vanilla, vanilla > 0 ? 100.0 * (vanilla - merged) / vanilla : 0.0);
	}
}
