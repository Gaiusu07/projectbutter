package com.butter.mixin.chunk;

import com.butter.opt.chunk.mesh.FacingGroupsHolder;
import com.butter.opt.chunk.mesh.QuadFacingSorter;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

import java.util.EnumMap;
import java.util.Map;

@Mixin(SectionCompiler.Results.class)
public class SectionCompilerResultsFacingMixin implements FacingGroupsHolder {
	@Unique
	private final Map<ChunkSectionLayer, QuadFacingSorter.Groups> butter$groups = new EnumMap<>(ChunkSectionLayer.class);

	@Unique
	private final Map<ChunkSectionLayer, int[]> butter$materials = new EnumMap<>(ChunkSectionLayer.class);

	@Unique
	private volatile int butter$compactMask = 0;

	@Unique
	private volatile long butter$bounds = 0L;

	@Unique
	private volatile int butter$lod = 0;

	@Override
	public int butter$lodLevel() {
		return butter$lod;
	}

	@Override
	public void butter$setLodLevel(int level) {
		butter$lod = level;
	}

	@Override
	public long butter$geometryBounds() {
		return butter$bounds;
	}

	@Override
	public void butter$setGeometryBounds(long bounds) {
		butter$bounds = bounds;
	}

	@Override
	public int butter$compactLayerMask() {
		return butter$compactMask;
	}

	@Override
	public void butter$setCompactLayerMask(int mask) {
		butter$compactMask = mask;
	}

	@Override
	public Map<ChunkSectionLayer, QuadFacingSorter.Groups> butter$facingGroups() {
		return butter$groups != null ? butter$groups : Map.of();
	}

	@Override
	public Map<ChunkSectionLayer, int[]> butter$materialIds() {
		return butter$materials != null ? butter$materials : Map.of();
	}
}
