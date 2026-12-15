package com.butter.api.vulkan;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;

import java.util.List;
import java.util.Objects;

/**
 * Default {@link VulkanVertexFormatProvider} supplying 16-byte quantized COMPACT chunk layout,
 * 28-byte standard COMPACT layout, and 68-byte EXTENDED_SHADER layouts.
 */
public final class DefaultVulkanVertexFormatProvider implements VulkanVertexFormatProvider {
	public static final String ATTR_POSITION = "position";
	public static final String ATTR_COLOR = "color";
	public static final String ATTR_UV0 = "uv0";
	public static final String ATTR_UV2_LIGHT = "uv2_light";
	public static final String ATTR_NORMAL = "normal";
	public static final String ATTR_TANGENT = "tangent";
	public static final String ATTR_MATERIAL_ID = "material_id";
	public static final String ATTR_MID_TEX_COORD = "mid_tex_coord";

	private static final VertexLayoutDescriptor CHUNK_COMPACT_QUANTIZED = createQuantizedChunkLayout();
	private static final VertexLayoutDescriptor CHUNK_COMPACT = createCompactLayout(VertexLayoutDescriptor.GeometryDomain.CHUNK);
	private static final VertexLayoutDescriptor ENTITY_COMPACT = createCompactLayout(VertexLayoutDescriptor.GeometryDomain.ENTITY);
	private static final VertexLayoutDescriptor CHUNK_EXTENDED = createExtendedLayout(VertexLayoutDescriptor.GeometryDomain.CHUNK);
	private static final VertexLayoutDescriptor ENTITY_EXTENDED = createExtendedLayout(VertexLayoutDescriptor.GeometryDomain.ENTITY);

	@Override
	public VertexLayoutMode getActiveLayoutMode() {
		return ButterVulkanApi.getInstance()
			.getShaderBackend()
			.filter(ButterShaderBridge::isShaderPackActive)
			.map(ButterShaderBridge::getPreferredVertexLayout)
			.orElse(VertexLayoutMode.COMPACT);
	}

	@Override
	public VertexLayoutDescriptor getChunkVertexLayout() {
		VertexLayoutMode mode = getActiveLayoutMode();
		if (mode == VertexLayoutMode.EXTENDED_SHADER) {
			return CHUNK_EXTENDED;
		}
		ButterConfig config = ButterConfigManager.get();
		if (config.general.modEnabled
			&& config.vulkanChunk.compactVertexLayout
			&& config.vulkanChunk.compactTerrainVertexFormat
			&& !ButterVulkanApi.isShaderBackendActive()) {
			return CHUNK_COMPACT_QUANTIZED;
		}
		return CHUNK_COMPACT;
	}

	@Override
	public VertexLayoutDescriptor getEntityVertexLayout() {
		return getLayout(VertexLayoutDescriptor.GeometryDomain.ENTITY, getActiveLayoutMode());
	}

	@Override
	public VertexLayoutDescriptor getLayout(VertexLayoutDescriptor.GeometryDomain domain, VertexLayoutMode mode) {
		Objects.requireNonNull(domain, "domain must not be null");
		Objects.requireNonNull(mode, "mode must not be null");
		return switch (domain) {
			case CHUNK -> {
				if (mode == VertexLayoutMode.EXTENDED_SHADER) {
					yield CHUNK_EXTENDED;
				}
				ButterConfig config = ButterConfigManager.get();
				if (config.general.modEnabled
					&& config.vulkanChunk.compactVertexLayout
					&& config.vulkanChunk.compactTerrainVertexFormat
					&& !ButterVulkanApi.isShaderBackendActive()) {
					yield CHUNK_COMPACT_QUANTIZED;
				}
				yield CHUNK_COMPACT;
			}
			case ENTITY -> mode == VertexLayoutMode.EXTENDED_SHADER ? ENTITY_EXTENDED : ENTITY_COMPACT;
		};
	}

	private static VertexLayoutDescriptor createQuantizedChunkLayout() {
		List<VertexAttribute> attrs = List.of(
			new VertexAttribute(ATTR_POSITION, 0, 3, 6, 0, true, false),
			new VertexAttribute(ATTR_UV2_LIGHT, 3, 2, 2, 6, false, true),
			new VertexAttribute(ATTR_COLOR, 1, 4, 4, 8, true, false),
			new VertexAttribute(ATTR_UV0, 2, 2, 4, 12, true, false)
		);
		return new VertexLayoutDescriptor(VertexLayoutMode.COMPACT, VertexLayoutDescriptor.GeometryDomain.CHUNK, 16, attrs);
	}

	private static VertexLayoutDescriptor createCompactLayout(VertexLayoutDescriptor.GeometryDomain domain) {
		List<VertexAttribute> attrs = List.of(
			new VertexAttribute(ATTR_POSITION, 0, 3, 12, 0, false, false),
			new VertexAttribute(ATTR_COLOR, 1, 4, 4, 12, true, false),
			new VertexAttribute(ATTR_UV0, 2, 2, 8, 16, false, false),
			new VertexAttribute(ATTR_UV2_LIGHT, 3, 2, 4, 24, false, true)
		);
		return new VertexLayoutDescriptor(VertexLayoutMode.COMPACT, domain, 28, attrs);
	}

	private static VertexLayoutDescriptor createExtendedLayout(VertexLayoutDescriptor.GeometryDomain domain) {
		List<VertexAttribute> attrs = List.of(
			new VertexAttribute(ATTR_POSITION, 0, 3, 12, 0, false, false),
			new VertexAttribute(ATTR_COLOR, 1, 4, 4, 12, true, false),
			new VertexAttribute(ATTR_UV0, 2, 2, 8, 16, false, false),
			new VertexAttribute(ATTR_UV2_LIGHT, 3, 2, 4, 24, false, true),
			new VertexAttribute(ATTR_NORMAL, 4, 3, 12, 28, false, false),
			new VertexAttribute(ATTR_TANGENT, 5, 4, 16, 40, false, false),
			new VertexAttribute(ATTR_MATERIAL_ID, 6, 1, 4, 56, false, true),
			new VertexAttribute(ATTR_MID_TEX_COORD, 7, 2, 8, 60, false, false)
		);
		return new VertexLayoutDescriptor(VertexLayoutMode.EXTENDED_SHADER, domain, 68, attrs);
	}
}
