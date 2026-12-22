package com.butter.mixin.visibility;

import com.butter.opt.chunk.HiddenSectionPrebuilder;
import com.butter.opt.chunk.lod.SectionLod;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Once per frame, after vanilla collected the visible sections to build: hidden sections are started when there
 * are none ({@link HiddenSectionPrebuilder}), and sections change between simplified and full detail.
 */
@Mixin(LevelExtractor.class)
public class LevelExtractorSectionWorkMixin {
	@Shadow
	@Final
	private Minecraft minecraft;

	@Shadow
	private ClientLevel level;

	@Shadow
	private SectionUpdateTracker sectionUpdateTracker;

	@Shadow
	@Final
	private LevelRenderState levelRenderState;

	@Inject(method = "extract", at = @At("RETURN"))
	private void butter$sectionWork(DeltaTracker deltaTracker, Camera camera, float partialTick, CallbackInfo ci) {
		if (level == null) {
			return;
		}
		HiddenSectionPrebuilder.getInstance().onFrame(minecraft, level, sectionUpdateTracker, camera.position(),
			!levelRenderState.sectionUpdateRenderStates.isEmpty());
		SectionLod.getInstance().onFrame(minecraft.levelRenderer.visibleSections());
	}
}
