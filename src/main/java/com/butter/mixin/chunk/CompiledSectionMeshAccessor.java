package com.butter.mixin.chunk;

import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Lets Butter tell a closed mesh (its upload flag maps cleared by {@code close()}) from a live one. */
@Mixin(CompiledSectionMesh.class)
public interface CompiledSectionMeshAccessor {
	@Accessor("vertexBufferUploaded")
	Map<ChunkSectionLayer, AtomicBoolean> butter$getVertexBufferUploaded();
}
