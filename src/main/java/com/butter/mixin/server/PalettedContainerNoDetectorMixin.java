package com.butter.mixin.server;

import com.butter.opt.server.ServerTweaks;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.util.ThreadingDetector;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * With the debug lock skipped ({@link PalettedContainerNoLockMixin}) nothing uses the five objects it is
 * made of, about 150 bytes for the blocks and again for the biomes of every section of every loaded
 * chunk. They are not created at all then.
 */
@Mixin(PalettedContainer.class)
public class PalettedContainerNoDetectorMixin {
	@WrapOperation(method = "<init>*", at = @At(value = "NEW", target = "(Ljava/lang/String;)Lnet/minecraft/util/ThreadingDetector;"), require = 0)
	private ThreadingDetector butter$noDetector(String name, Operation<ThreadingDetector> original) {
		return ServerTweaks.skipChunkLocks() ? null : original.call(name);
	}
}
