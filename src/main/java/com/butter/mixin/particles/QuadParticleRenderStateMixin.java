package com.butter.mixin.particles;

import com.butter.opt.particles.ParticleRecords;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Map;
import java.util.function.Function;

/** Particles come in runs of the same layer, whose hash is slow to work out: the last one is remembered. */
@Mixin(QuadParticleRenderState.class)
public class QuadParticleRenderStateMixin implements ParticleRecords {
	@Shadow
	@Final
	private Map<SingleQuadParticle.Layer, ?> particles;

	@Unique
	private Object butter$lastLayer;
	@Unique
	private Object butter$lastStorage;

	/** Entries are never removed from the map, only emptied. */
	@WrapOperation(method = "add", at = @At(value = "INVOKE", target = "Ljava/util/Map;computeIfAbsent(Ljava/lang/Object;Ljava/util/function/Function;)Ljava/lang/Object;"))
	private Object butter$sameLayerAgain(Map<Object, Object> map, Object layer, Function<Object, Object> create, Operation<Object> original) {
		if (layer == this.butter$lastLayer && this.butter$lastStorage != null) {
			return this.butter$lastStorage;
		}
		Object storage = original.call(map, layer, create);
		this.butter$lastLayer = layer;
		this.butter$lastStorage = storage;
		return storage;
	}

	@Override
	public Layer butter$records(SingleQuadParticle.Layer layer) {
		return (Layer) this.particles.get(layer);
	}
}
