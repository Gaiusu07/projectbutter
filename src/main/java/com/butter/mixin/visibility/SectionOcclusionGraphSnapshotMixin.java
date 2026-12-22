package com.butter.mixin.visibility;

import com.butter.opt.chunk.SectionCopyPool;
import com.butter.opt.visibility.ReusableLongSet;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.Future;

/**
 * Each full visibility search gets its own copy of the empty sections and the loaded chunks. At a
 * high render distance the first is one array of over a megabyte, which the default garbage
 * collector has to place outside its normal areas and which can start a collection by itself. The
 * search before has finished with its copy by then, so the arrays are used again.
 */
@Mixin(SectionOcclusionGraph.class)
public class SectionOcclusionGraphSnapshotMixin {
	@Shadow
	private Future<?> fullUpdateTask;

	/** The search the reused sets were last given to. */
	@Unique
	private Future<?> butter$snapshotUser;
	@Unique
	private ReusableLongSet butter$emptyCopy;
	@Unique
	private ReusableLongSet butter$loadedCopy;

	@WrapOperation(
		method = "scheduleFullUpdate",
		at = @At(value = "INVOKE", target = "Lit/unimi/dsi/fastutil/longs/LongOpenHashSet;clone()Lit/unimi/dsi/fastutil/longs/LongOpenHashSet;", ordinal = 0),
		require = 0
	)
	private LongOpenHashSet butter$copyEmptySections(LongOpenHashSet live, Operation<LongOpenHashSet> original) {
		if (!butter$canReuse()) {
			return original.call(live);
		}
		if (butter$emptyCopy == null) {
			butter$emptyCopy = new ReusableLongSet();
		}
		return butter$emptyCopy.copyFrom(live);
	}

	@WrapOperation(
		method = "scheduleFullUpdate",
		at = @At(value = "INVOKE", target = "Lit/unimi/dsi/fastutil/longs/LongOpenHashSet;clone()Lit/unimi/dsi/fastutil/longs/LongOpenHashSet;", ordinal = 1),
		require = 0
	)
	private LongOpenHashSet butter$copyLoadedChunks(LongOpenHashSet live, Operation<LongOpenHashSet> original) {
		if (!butter$canReuse()) {
			return original.call(live);
		}
		if (butter$loadedCopy == null) {
			butter$loadedCopy = new ReusableLongSet();
		}
		return butter$loadedCopy.copyFrom(live);
	}

	@Unique
	private boolean butter$canReuse() {
		return ReusableLongSet.isSupported() && SectionCopyPool.isEnabled()
			&& (butter$snapshotUser == null || butter$snapshotUser.isDone());
	}

	@Inject(method = "scheduleFullUpdate", at = @At("RETURN"))
	private void butter$rememberUser(CameraRenderState camera, CallbackInfo ci) {
		// While an older search still held the sets, this one got copies of its own.
		if (butter$snapshotUser == null || butter$snapshotUser.isDone()) {
			butter$snapshotUser = fullUpdateTask;
		}
	}
}
