package com.butter.opt.chunk.vertex;

import com.butter.core.ButterClientMod;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.minecraft.resources.Identifier;

import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compact-vertex twins of vanilla's terrain pipelines. Each twin copies its source pipeline whole
 * (defines, blending, depth, bind groups, the per-section instance binding, the fragment shader)
 * and swaps only vertex binding 0 for {@link CompactTerrainCodec#FORMAT} and the vertex shader
 * for {@code butter:core/terrain_compact}, which decodes the compact vertex and then does exactly
 * what vanilla's {@code core/terrain} vertex shader does. Overrides vanilla passes in (OIT,
 * wireframe) get their twins the same way.
 */
public final class CompactTerrainPipelines {
	public static final Identifier VERTEX_SHADER = Identifier.fromNamespaceAndPath("butter", "core/terrain_compact");
	private static final Identifier VANILLA_TERRAIN_SHADER = Identifier.withDefaultNamespace("core/terrain");

	private static final Map<RenderPipeline, RenderPipeline> TWINS = new IdentityHashMap<>();
	private static final Map<RenderPipeline, Boolean> WARNED = new IdentityHashMap<>();

	private CompactTerrainPipelines() {
	}

	/**
	 * The pipeline to draw Butter's compact region buffers with, in place of {@code source};
	 * null when {@code source} is not a vanilla-layout terrain pipeline this can mirror. Render
	 * thread only.
	 */
	public static RenderPipeline twinOf(RenderPipeline source) {
		if (source == null) {
			return null;
		}
		RenderPipeline twin = TWINS.get(source);
		if (twin != null || TWINS.containsKey(source)) {
			return twin;
		}
		twin = createTwin(source);
		TWINS.put(source, twin);
		return twin;
	}

	/**
	 * Compiles a twin for drawing. A twin that fails to compile (a driver rejecting the shader)
	 * turns compact vertices off, so the next frame rebuilds terrain in vanilla's layout instead
	 * of drawing nothing. Returns null on failure.
	 */
	public static com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline compile(RenderPipeline twin) {
		try {
			return com.mojang.blaze3d.systems.RenderSystem.getCompiledPipeline(twin);
		} catch (Throwable t) {
			CompactTerrainCodec.trip("compile " + twin.getLocation(), t);
			return null;
		}
	}

	private static RenderPipeline createTwin(RenderPipeline source) {
		Map<ShaderType, Identifier> shaders = source.getShaders();
		List<VertexFormat> bindings = source.getVertexFormatBindings();
		if (!VANILLA_TERRAIN_SHADER.equals(shaders.get(ShaderType.VERTEX))
			|| bindings.isEmpty()
			|| bindings.get(0) != DefaultVertexFormat.BLOCK) {
			if (WARNED.put(source, Boolean.TRUE) == null) {
				ButterClientMod.LOGGER.warn("[Butter] Terrain pipeline {} does not use vanilla's terrain vertex shader; it cannot draw compact vertices.", source.getLocation());
			}
			return null;
		}
		Map<ShaderType, Identifier> twinShaders = new EnumMap<>(ShaderType.class);
		twinShaders.putAll(shaders);
		twinShaders.put(ShaderType.VERTEX, VERTEX_SHADER);
		VertexFormat[] twinBindings = bindings.toArray(new VertexFormat[0]);
		twinBindings[0] = CompactTerrainCodec.FORMAT;
		Identifier location = Identifier.fromNamespaceAndPath(
			"butter",
			"compact/" + source.getLocation().getNamespace() + "/" + source.getLocation().getPath()
		);
		return new Twin(location, twinShaders, source, twinBindings);
	}

	private static final class Twin extends RenderPipeline {
		private Twin(Identifier location, Map<ShaderType, Identifier> shaders, RenderPipeline source, VertexFormat[] bindings) {
			super(
				location,
				shaders,
				source.getShaderDefines(),
				source.getBindGroupLayouts(),
				source.getColorTargetStates().toArray(new ColorTargetState[0]),
				source.getDepthStencilState(),
				source.getPolygonMode(),
				source.isCull(),
				bindings,
				source.getPrimitiveTopology(),
				source.pushConstantSize(),
				source.getSortKey()
			);
		}
	}
}
