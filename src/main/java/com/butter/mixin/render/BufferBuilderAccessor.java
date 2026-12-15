package com.butter.mixin.render;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** What {@code DirectVertexWriter} needs to append whole quads to a {@link BufferBuilder} at once. */
@Mixin(BufferBuilder.class)
public interface BufferBuilderAccessor {
	@Accessor("buffer")
	ByteBufferBuilder butter$buffer();

	@Accessor("format")
	VertexFormat butter$format();

	@Accessor("primitiveTopology")
	PrimitiveTopology butter$topology();

	@Accessor("building")
	boolean butter$building();

	@Accessor("vertices")
	int butter$vertices();

	@Accessor("vertices")
	void butter$setVertices(int vertices);

	@Accessor("vertexPointer")
	void butter$setVertexPointer(long pointer);

	@Accessor("elementsToFill")
	void butter$setElementsToFill(int elements);

	@Invoker("endLastVertex")
	void butter$endLastVertex();
}
