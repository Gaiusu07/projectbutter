package com.butter.opt.particles;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.mixin.render.PipelineCacheAccessor;
import com.butter.mixin.render.RenderSystemPipelineCacheAccessor;
import com.butter.opt.render.direct.DirectVertexWriter;
import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;
import org.lwjgl.system.MemoryUtil;

import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Particles sent to the graphics card as one record each (position, rotation, size, texture rectangle, colour,
 * light), which draws a quad for each record and works out its corners. The game writes the four corners instead,
 * twice the memory.
 *
 * <p>Records travel through the game's own particle buffer: one takes the room of exactly two of its vertices.
 * Each particle pipeline gets a twin that differs only in the vertex shader and the layout. Layers with a pipeline
 * of their own, resource packs that change the particle shader and shader packs keep the game's way, and so do the
 * first frames, while the twins compile in the background. Render thread only.
 */
public final class ParticleBatches {
	public static final int RECORD_BYTES = 56;
	private static final int VERTEX_BYTES = 28;
	private static final int INDICES_PER_QUAD = 6;
	private static final Identifier GAME_SHADER = Identifier.withDefaultNamespace("core/particle");
	private static final Identifier GAME_SHADER_FILE = Identifier.withDefaultNamespace("shaders/core/particle.vsh");
	private static final Identifier SHADER = Identifier.fromNamespaceAndPath("butter", "core/particle_batch");
	private static final VertexFormat FORMAT = VertexFormat.builder(1)
		.addAttribute("PositionTurn", GpuFormat.RGBA32_FLOAT)
		.addAttribute("TurnSize", GpuFormat.RGBA32_FLOAT)
		.addAttribute("Texture", GpuFormat.RGBA32_FLOAT)
		.addAttribute("Color", GpuFormat.RGBA8_UNORM)
		.addAttribute("UV2", GpuFormat.RG16_SINT)
		.build();

	private static final Map<RenderPipeline, RenderPipeline> TWINS = new IdentityHashMap<>();
	private static final Map<RenderPipeline, CompletableFuture<CompiledRenderPipeline.Pending>> COMPILING = new IdentityHashMap<>();
	/** Draws of the frame being prepared, and whether they hold records. */
	private static final Map<StagedVertexBuffer.Draw, Boolean> DRAWS = new IdentityHashMap<>();
	private static PipelineCache cache;
	private static boolean gameShaderChanged;
	private static boolean tripped;

	private static StagedVertexBuffer.ExecuteInfo drawing;
	private static long records;

	static {
		ButterConfigManager.addListener(ignored -> tripped = false);
	}

	private ParticleBatches() {
	}

	/** Writes a layer's particles as records. False when the game has to write them. */
	public static boolean write(QuadParticleRenderState state, SingleQuadParticle.Layer layer, StagedVertexBuffer.Draw draw, VertexConsumer consumer) {
		try {
			Boolean batched = DRAWS.get(draw);
			if (batched == null) {
				batched = canBatch(layer);
				DRAWS.put(draw, batched);
			}
			if (!batched) {
				return false;
			}
			ParticleRecords.Layer particles = ((ParticleRecords) state).butter$records(layer);
			int count = particles == null ? 0 : particles.butter$recordCount();
			if (count == 0) {
				return true;
			}
			// The buffer counts in quads, the room of two records: an odd one out is followed by one of no size.
			int even = count + 1 & ~1;
			long ptr = DirectVertexWriter.begin(consumer, DirectVertexWriter.PARTICLE, even * 2);
			if (ptr == 0L) {
				DRAWS.put(draw, false);
				tripped = true;
				return false;
			}
			particles.butter$writeRecords(ptr);
			if (even != count) {
				MemoryUtil.memSet(ptr + (long) count * RECORD_BYTES, 0, RECORD_BYTES);
			}
			records += count;
			return true;
		} catch (Throwable t) {
			trip(t);
			DRAWS.put(draw, false);
			return false;
		}
	}

	private static boolean canBatch(SingleQuadParticle.Layer layer) {
		var config = ButterConfigManager.get();
		if (tripped || !config.general.modEnabled || !config.modpackEntities.fastParticles || !DirectVertexWriter.isEnabled()
			|| DefaultVertexFormat.PARTICLE.getVertexSize() != VERTEX_BYTES || ButterVulkanApi.isShaderBackendActive()) {
			return false;
		}
		PipelineCache now = RenderSystemPipelineCacheAccessor.butter$currentPipelineCache();
		if (now == null) {
			return false;
		}
		if (now != cache) { // resources were loaded again
			cache = now;
			COMPILING.clear();
			gameShaderChanged = Minecraft.getInstance().getResourceManager().getResource(GAME_SHADER_FILE)
				.map(resource -> !"vanilla".equals(resource.sourcePackId())).orElse(true);
		}
		if (gameShaderChanged) {
			return false;
		}
		// Every one is asked for right away, so that they compile side by side.
		boolean ready = isReady(layer.pipeline());
		if (layer.oitPipelineSet() != null && Minecraft.getInstance().options.improvedTransparency().get()) {
			for (OitStage stage : OitStage.values()) {
				ready &= isReady(layer.oitPipelineSet().getPipeline(stage));
			}
		}
		return ready;
	}

	private static boolean isReady(RenderPipeline source) {
		RenderPipeline twin = twinOf(source);
		if (twin == null) {
			return false;
		}
		PipelineCacheAccessor compiled = (PipelineCacheAccessor) cache;
		if (compiled.butter$cache().containsKey(twin)) {
			return true;
		}
		CompletableFuture<CompiledRenderPipeline.Pending> compile = COMPILING.get(twin);
		if (compile == null) {
			COMPILING.put(twin, compiled.butter$device().compilePipeline(twin, compiled.butter$shaderSource(), Util.backgroundExecutor()));
			return false;
		}
		if (!compile.isDone()) {
			return false;
		}
		CompiledRenderPipeline pipeline = compile.join().finishCompile();
		if (pipeline == null) {
			throw new IllegalStateException("Could not compile " + twin.getLocation());
		}
		cache.insert(twin, pipeline);
		COMPILING.remove(twin);
		return true;
	}

	private static RenderPipeline twinOf(RenderPipeline source) {
		if (TWINS.containsKey(source)) {
			return TWINS.get(source);
		}
		RenderPipeline twin = null;
		List<VertexFormat> bindings = source.getVertexFormatBindings();
		if (GAME_SHADER.equals(source.getShaders().get(ShaderType.VERTEX)) && bindings.stream().filter(Objects::nonNull).count() == 1L
			&& bindings.get(0) == DefaultVertexFormat.PARTICLE && source.getPrimitiveTopology() == PrimitiveTopology.QUADS) {
			twin = new Twin(source);
		}
		TWINS.put(source, twin);
		return twin;
	}

	/** A draw is about to be recorded. */
	public static void beginDraw(StagedVertexBuffer.Draw draw, StagedVertexBuffer.ExecuteInfo info) {
		drawing = info != null && Boolean.TRUE.equals(DRAWS.get(draw)) ? info : null;
	}

	/** Whether the draw being recorded holds records. */
	public static boolean isDrawing() {
		return drawing != null;
	}

	public static RenderPipeline pipelineFor(RenderPipeline source) {
		return drawing == null ? source : twinOf(source);
	}

	public static int recordCount() {
		return drawing.indexCount() * 2 / INDICES_PER_QUAD;
	}

	public static long recordOffset() {
		return (long) drawing.baseVertex() * VERTEX_BYTES;
	}

	public static void endFrame() {
		DRAWS.clear();
		drawing = null;
	}

	/** Particles drawn as records so far. */
	public static long recordsWritten() {
		return records;
	}

	private static void trip(Throwable t) {
		if (!tripped) {
			tripped = true;
			ButterClientMod.LOGGER.warn("[Butter] Drawing particles in batches disabled after an error.", t);
		}
	}

	private static final class Twin extends RenderPipeline {
		private Twin(RenderPipeline source) {
			super(
				Identifier.fromNamespaceAndPath("butter", "batch/" + source.getLocation().getNamespace() + "/" + source.getLocation().getPath()),
				shaders(source),
				source.getShaderDefines(),
				source.getBindGroupLayouts(),
				source.getColorTargetStates().toArray(new ColorTargetState[0]),
				source.getDepthStencilState(),
				source.getPolygonMode(),
				source.isCull(),
				formats(source),
				source.getPrimitiveTopology(),
				source.pushConstantSize(),
				source.getSortKey()
			);
		}

		/** One entry per slot, empty ones included. */
		private static VertexFormat[] formats(RenderPipeline source) {
			VertexFormat[] formats = source.getVertexFormatBindings().toArray(new VertexFormat[0]);
			formats[0] = FORMAT;
			return formats;
		}

		private static Map<ShaderType, Identifier> shaders(RenderPipeline source) {
			Map<ShaderType, Identifier> shaders = new EnumMap<>(ShaderType.class);
			shaders.putAll(source.getShaders());
			shaders.put(ShaderType.VERTEX, SHADER);
			return shaders;
		}
	}
}
