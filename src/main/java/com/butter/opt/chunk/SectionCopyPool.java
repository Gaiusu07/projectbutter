package com.butter.opt.chunk;

import com.butter.config.ButterConfigManager;
import com.mojang.blaze3d.systems.RenderSystem;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;

/**
 * Hands out the same copy of a section's blocks for as long as the blocks stay the same.
 *
 * <p>Building a section needs a copy of it and of the 26 around it, so build threads never read
 * blocks the game is changing. Vanilla shares those copies only within one frame; while chunks
 * load, the same section is copied again and again for its neighbours, and the copies waiting for a
 * build thread are most of what each garbage collection pause has to move. A copy is only ever
 * read, so it can serve every build until a block changes.
 *
 * <p>Whether anything changed is decided by comparing the stored ids and the palette with the live
 * section, which costs no more than copying them, and does not depend on who changed it or how.
 * Copies unused for one to two seconds are let go. Render thread only; other threads copy as usual.
 */
public final class SectionCopyPool {
	private static final int MAX_PER_GENERATION = 4096;
	private static final long GENERATION_NANOS = 1_000_000_000L;

	/** Implemented by {@link PalettedContainer}. */
	public interface ContentComparable {
		/** Whether reading any position of {@code copy} gives what reading it here gives now. */
		boolean butter$sameContent(PalettedContainer<?> copy);
	}

	private static Reference2ObjectOpenHashMap<PalettedContainer<BlockState>, PalettedContainer<BlockState>> recent = new Reference2ObjectOpenHashMap<>();
	private static Reference2ObjectOpenHashMap<PalettedContainer<BlockState>, PalettedContainer<BlockState>> older = new Reference2ObjectOpenHashMap<>();
	private static long generationStart = 0L;
	private static long copied = 0L;

	private SectionCopyPool() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.vulkanChunk.reuseBlockCopies;
	}

	/** A copy that still matches {@code source}, or null when a new one is needed: hand that to {@link #keep}. */
	public static PalettedContainer<BlockState> find(PalettedContainer<BlockState> source) {
		if (!RenderSystem.isOnRenderThread() || !isEnabled()) {
			return null;
		}
		long now = System.nanoTime();
		if (now - generationStart > GENERATION_NANOS || recent.size() >= MAX_PER_GENERATION) {
			var emptied = older;
			emptied.clear();
			older = recent;
			recent = emptied;
			generationStart = now;
		}
		PalettedContainer<BlockState> copy = recent.get(source);
		if (copy == null) {
			copy = older.get(source);
			if (copy == null) {
				return null;
			}
			recent.put(source, copy);
		}
		if (!((ContentComparable) source).butter$sameContent(copy)) {
			return null;
		}
		return copy;
	}

	public static void keep(PalettedContainer<BlockState> source, PalettedContainer<BlockState> copy) {
		if (!RenderSystem.isOnRenderThread()) {
			return;
		}
		copied++;
		if (copy == null || !isEnabled()) {
			return;
		}
		recent.put(source, copy);
	}

	/** The world is gone. */
	public static void clear() {
		recent = new Reference2ObjectOpenHashMap<>();
		older = new Reference2ObjectOpenHashMap<>();
	}

	/** Copies made for builds so far, shared or not. */
	public static long copiesMade() {
		return copied;
	}
}
