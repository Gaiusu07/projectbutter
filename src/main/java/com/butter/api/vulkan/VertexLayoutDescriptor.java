package com.butter.api.vulkan;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable vertex format descriptor for a specific {@link GeometryDomain} and {@link VertexLayoutMode}.
 */
public final class VertexLayoutDescriptor {
	public enum GeometryDomain {
		CHUNK,
		ENTITY
	}

	private final VertexLayoutMode mode;
	private final GeometryDomain domain;
	private final int strideBytes;
	private final List<VertexAttribute> attributes;

	public VertexLayoutDescriptor(
		VertexLayoutMode mode,
		GeometryDomain domain,
		int strideBytes,
		List<VertexAttribute> attributes
	) {
		this.mode = Objects.requireNonNull(mode, "mode must not be null");
		this.domain = Objects.requireNonNull(domain, "domain must not be null");
		if (strideBytes <= 0) {
			throw new IllegalArgumentException("strideBytes must be positive");
		}
		this.strideBytes = strideBytes;
		this.attributes = List.copyOf(Objects.requireNonNull(attributes, "attributes must not be null"));
	}

	public VertexLayoutMode mode() {
		return mode;
	}

	public GeometryDomain domain() {
		return domain;
	}

	public int strideBytes() {
		return strideBytes;
	}

	public List<VertexAttribute> attributes() {
		return attributes;
	}

	public boolean hasAttribute(String name) {
		return getAttribute(name).isPresent();
	}

	public Optional<VertexAttribute> getAttribute(String name) {
		if (name == null) {
			return Optional.empty();
		}
		for (VertexAttribute attribute : attributes) {
			if (attribute.name().equals(name)) {
				return Optional.of(attribute);
			}
		}
		return Optional.empty();
	}

	public boolean supportsExtendedShaderAttributes() {
		return mode == VertexLayoutMode.EXTENDED_SHADER;
	}
}
