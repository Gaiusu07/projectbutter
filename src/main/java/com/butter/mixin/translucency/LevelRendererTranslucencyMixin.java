package com.butter.mixin.translucency;

import com.butter.opt.translucency.AsyncTranslucencySorter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import net.minecraft.world.phys.Vec3;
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

	@Inject(method = "scheduleResort", at = @At("HEAD"), cancellable = true)
	private void butter$onScheduleResort(
		SectionRenderDispatcher.RenderSection section,
		TranslucencyPointOfView pov,
		Vec3 cameraPos,
		boolean forceResort,
		boolean isNear,
		CallbackInfo ci
	) {
		try {
			if (section == null
				|| !section.hasTranslucentGeometry()
				|| section.transparencyResortingScheduled()) {
				return;
			}
			Minecraft mc = Minecraft.getInstance();
			if (mc.gameRenderer != null && mc.gameRenderer.useImprovedTransparency()) {
				// Order-independent transparency: nothing is sorted at all.
				return;
			}
			AsyncTranslucencySorter sorter = AsyncTranslucencySorter.getInstance();
			switch (sorter.decideResort(section.getSectionNode(), cameraPos, forceResort, isNear)) {
				case VANILLA -> {
				}
				case SKIP -> ci.cancel();
				case RESORT -> {
					if (!section.getSectionMesh().isDifferentPointOfView(pov.set(cameraPos, section.getSectionNode()))) {
						sorter.noteForcedResort();
					}
					section.resortTransparency();
					ci.cancel();
				}
			}
		} catch (Throwable t) {
			AsyncTranslucencySorter.getInstance().tripFallback("LevelRenderer.scheduleResort", t);
		}
	}
}
