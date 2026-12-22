package com.butter.mixin.particles;

import com.butter.opt.particles.ParticleBatches;
import com.butter.opt.particles.ParticleRecords;
import net.minecraft.util.ARGB;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** Twelve numbers in the order of the record, then colour and light. */
@Mixin(targets = "net.minecraft.client.renderer.state.level.QuadParticleRenderState$Storage")
public class QuadParticleStorageMixin implements ParticleRecords.Layer {
	@Shadow
	private float[] floatValues;
	@Shadow
	private int[] intValues;
	@Shadow
	private int currentParticleIndex;

	@Override
	public int butter$recordCount() {
		return this.currentParticleIndex;
	}

	@Override
	public void butter$writeRecords(long ptr) {
		float[] floats = this.floatValues;
		int[] ints = this.intValues;
		int count = this.currentParticleIndex;
		for (int i = 0, f = 0; i < count; i++, f += 12, ptr += ParticleBatches.RECORD_BYTES) {
			MemoryUtil.memPutFloat(ptr, floats[f]);
			MemoryUtil.memPutFloat(ptr + 4L, floats[f + 1]);
			MemoryUtil.memPutFloat(ptr + 8L, floats[f + 2]);
			MemoryUtil.memPutFloat(ptr + 12L, floats[f + 3]);
			MemoryUtil.memPutFloat(ptr + 16L, floats[f + 4]);
			MemoryUtil.memPutFloat(ptr + 20L, floats[f + 5]);
			MemoryUtil.memPutFloat(ptr + 24L, floats[f + 6]);
			MemoryUtil.memPutFloat(ptr + 28L, floats[f + 7]);
			MemoryUtil.memPutFloat(ptr + 32L, floats[f + 8]);
			MemoryUtil.memPutFloat(ptr + 36L, floats[f + 9]);
			MemoryUtil.memPutFloat(ptr + 40L, floats[f + 10]);
			MemoryUtil.memPutFloat(ptr + 44L, floats[f + 11]);
			MemoryUtil.memPutInt(ptr + 48L, ARGB.toABGR(ints[i * 2]));
			MemoryUtil.memPutInt(ptr + 52L, ints[i * 2 + 1]);
		}
	}
}
