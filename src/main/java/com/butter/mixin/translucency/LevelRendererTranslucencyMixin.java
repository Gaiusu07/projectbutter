package com.butter.mixin.translucency;

import com.butter.opt.translucency.AsyncTranslucencySorter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import net.minecraft.world.phys.Vec3;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Lets Butter decide when a translucent section is resorted ({@link LevelRenderer#scheduleResort}).
 *
 * <p>Vanilla resorts when the camera's block (relative to the section) changes. Butter instead
 * resorts on its geometric triggers: never for sections whose order can't change, on a face-plane
 * crossing for axis-aligned ones (which may happen inside one block, e.g. at the water surface),
 * and after enough movement for the rest. Sections Butter didn't classify keep vanilla's rule.
 */
@Mixin(value = LevelRenderer.class, priority = 1150)
public class LevelRendererTranslucencyMixin {
	@Inject(method = "scheduleTranslucentSectionResort", at = @At("HEAD"), cancellable = true, require = 0)
	private void butter$skipWhileStill(Vec3 cameraPos, CallbackInfo ci) {
		if (com.butter.opt.translucency.TranslucentResortGate.shouldSkip(cameraPos)) {
			ci.cancel();
		}
	}

	/** On the calls, not inside the method: it runs for every visible translucent section every frame, and an inject would allocate each time. */
	@WrapWithCondition(
		method = "scheduleTranslucentSectionResort",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;scheduleResort(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;Lnet/minecraft/client/renderer/chunk/TranslucencyPointOfView;Lnet/minecraft/world/phys/Vec3;ZZ)V")
	)
	private boolean butter$onScheduleResort(
		LevelRenderer renderer,
		SectionRenderDispatcher.RenderSection section,
		TranslucencyPointOfView pov,
		Vec3 cameraPos,
		boolean forceResort,
		boolean isNear
	) {
		try {
			if (section == null
				|| !section.hasTranslucentGeometry()
				|| section.transparencyResortingScheduled()) {
				return true;
			}
			Minecraft mc = Minecraft.getInstance();
			if (mc.gameRenderer != null && mc.gameRenderer.useImprovedTransparency()) {
				// Order-independent transparency: nothing is sorted at all.
				return true;
			}
			AsyncTranslucencySorter sorter = AsyncTranslucencySorter.getInstance();
			switch (sorter.decideResort(section.getSectionNode(), cameraPos, forceResort, isNear)) {
				case VANILLA -> {
				}
				case SKIP -> {
					return false;
				}
				case RESORT -> {
					if (!section.getSectionMesh().isDifferentPointOfView(pov.set(cameraPos, section.getSectionNode()))) {
						sorter.noteForcedResort();
					}
					section.resortTransparency();
					return false;
				}
			}
		} catch (Throwable t) {
			AsyncTranslucencySorter.getInstance().tripFallback("LevelRenderer.scheduleResort", t);
		}
		return true;
	}
}
