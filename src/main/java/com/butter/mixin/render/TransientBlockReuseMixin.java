package com.butter.mixin.render;

import com.butter.config.ButterConfigManager;
import com.mojang.renderpearl.backend.util.TransientBlockAllocator;
import it.unimi.dsi.fastutil.objects.ReferenceArrayList;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Vanilla's transient GPU memory (staging, uniforms) works in blocks. A block used in a frame comes back to the free
 * list once the GPU is done with that frame, and {@code rotate()} frees every block still on the free list at the end
 * of the next frame. With frames in flight, the blocks usually come back after the next frame already ran out of free
 * ones and created new blocks, so each frame creates blocks and frees others: {@code vmaCreateBuffer} and
 * {@code vmaDestroyBuffer} on the render thread every frame. Here {@code rotate()} keeps as many free blocks as the
 * peak used per frame in the last few seconds and frees only the rest. Blocks are reused only after the GPU released
 * them, as before; only their freeing is delayed. {@code close()} still frees everything.
 */
@Mixin(TransientBlockAllocator.class)
public class TransientBlockReuseMixin<T extends TransientBlockAllocator.Allocator.Block> {
	/** Rotations per window of the peak-usage measure (about 2 s at 120 FPS). */
	@Unique
	private static final int BUTTER$WINDOW = 240;

	@Shadow
	@Final
	private ReferenceArrayList<T> freeBlocks;

	@Shadow
	@Final
	private ReferenceArrayList<T> usedBlocks;

	@Unique
	private final ReferenceArrayList<T> butter$kept = new ReferenceArrayList<>();
	@Unique
	private int butter$peakThisWindow;
	@Unique
	private int butter$peakLastWindow;
	@Unique
	private int butter$rotations;
	@Unique
	private boolean butter$closing;

	@Inject(method = "close", at = @At("HEAD"))
	private void butter$onClose(CallbackInfo ci) {
		this.butter$closing = true;
	}

	@Inject(method = "rotate", at = @At("HEAD"))
	private void butter$keepFreeBlocks(CallbackInfoReturnable<Runnable> cir) {
		this.butter$kept.clear();
		int used = this.usedBlocks.size();
		if (used > this.butter$peakThisWindow) {
			this.butter$peakThisWindow = used;
		}
		if (++this.butter$rotations >= BUTTER$WINDOW) {
			this.butter$rotations = 0;
			this.butter$peakLastWindow = this.butter$peakThisWindow;
			this.butter$peakThisWindow = used;
		}
		if (this.butter$closing || !ButterConfigManager.get().general.modEnabled) {
			return;
		}
		int keep = Math.min(this.freeBlocks.size(), Math.max(this.butter$peakThisWindow, this.butter$peakLastWindow));
		for (int i = 0; i < keep; i++) {
			this.butter$kept.add(this.freeBlocks.pop());
		}
	}

	@Inject(method = "rotate", at = @At("RETURN"))
	private void butter$restoreFreeBlocks(CallbackInfoReturnable<Runnable> cir) {
		if (!this.butter$kept.isEmpty()) {
			this.freeBlocks.addAll(this.butter$kept);
			this.butter$kept.clear();
		}
	}
}
