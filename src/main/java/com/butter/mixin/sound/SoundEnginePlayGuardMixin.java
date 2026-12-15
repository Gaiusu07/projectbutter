package com.butter.mixin.sound;

import com.butter.opt.sound.SoundPlayGuard;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.audio.Library;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Right before a sound takes a channel (vanilla blocks the render thread on the sound thread there), lets
 * {@link SoundPlayGuard} drop sounds nobody can hear. Subtitle listeners were already told, as in vanilla.
 */
@Mixin(SoundEngine.class)
public class SoundEnginePlayGuardMixin {
	@Shadow
	@Final
	private Library library;

	@Shadow
	private int tickCount;

	@Inject(
		method = "play",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/sounds/ChannelAccess;createHandle(Lcom/mojang/blaze3d/audio/Library$Pool;)Ljava/util/concurrent/CompletableFuture;"
		),
		cancellable = true,
		require = 0
	)
	private void butter$dropUnheardSound(
		SoundInstance instance,
		CallbackInfoReturnable<SoundEngine.PlayResult> cir,
		@Local(name = "sound") Sound sound,
		@Local(name = "attenuationDistance") float attenuationDistance,
		@Local(name = "position") Vec3 position,
		@Local(name = "isLooping") boolean isLooping
	) {
		SoundEngine self = (SoundEngine) (Object) this;
		if (SoundPlayGuard.shouldDrop(instance, sound, attenuationDistance, position, isLooping,
			self.getListenerTransform().position(), (LibraryChannelsAccessor) this.library, this.tickCount)) {
			cir.setReturnValue(SoundEngine.PlayResult.NOT_STARTED);
		}
	}
}
