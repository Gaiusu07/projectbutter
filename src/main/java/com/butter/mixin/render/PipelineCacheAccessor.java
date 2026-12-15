package com.butter.mixin.render;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

@Mixin(PipelineCache.class)
public interface PipelineCacheAccessor {
	@Accessor("device")
	GpuDevice butter$device();

	@Accessor("shaderSource")
	ShaderSource butter$shaderSource();

	@Accessor("cache")
	Map<RenderPipeline, CompiledRenderPipeline> butter$cache();
}
