package com.butter.mixin.chunk;

import com.mojang.blaze3d.vertex.BufferBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(BufferBuilder.class)
public interface BufferBuilderVertexCountAccessor {
	@Accessor("vertices")
	int butter$getVertices();
}
