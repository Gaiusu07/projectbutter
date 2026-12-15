package com.butter.mixin.visibility;

import com.butter.opt.visibility.BitwiseVisibilityMask;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Exposes the packed 64-bit visibility bitmask directly from {@link CompiledSectionMesh}.
 */
@Mixin(value = CompiledSectionMesh.class, priority = 1150)
public class CompiledSectionMeshBitmaskMixin implements BitwiseVisibilityMask.Holder {
	@Shadow
	@Final
	private VisibilitySet visibilitySet;

	@Override
	public long butter$getVisibilityBitmask() {
		if (visibilitySet instanceof BitwiseVisibilityMask.Holder holder) {
			return holder.butter$getVisibilityBitmask();
		}
		return BitwiseVisibilityMask.ALL_VISIBLE_MASK;
	}
}
