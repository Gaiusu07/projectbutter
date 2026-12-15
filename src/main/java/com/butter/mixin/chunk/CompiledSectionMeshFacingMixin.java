package com.butter.mixin.chunk;

import com.butter.opt.chunk.mesh.FacingGroupsHolder;
import com.butter.opt.chunk.mesh.QuadFacingSorter;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.TranslucencyPointOfView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.EnumMap;
import java.util.Map;

/** Keeps the facing groups computed at compile time alongside the mesh, for the upload. */
@Mixin(CompiledSectionMesh.class)
public class CompiledSectionMeshFacingMixin implements FacingGroupsHolder {
	@Unique
	private Map<ChunkSectionLayer, QuadFacingSorter.Groups> butter$groups = Map.of();
	@Unique
	private Map<ChunkSectionLayer, int[]> butter$materials = Map.of();

	@Inject(method = "<init>", at = @At("RETURN"))
	private void butter$copyFacingGroups(TranslucencyPointOfView pov, SectionCompiler.Results results, long time, CallbackInfo ci) {
		if ((Object) results instanceof FacingGroupsHolder holder && !holder.butter$facingGroups().isEmpty()) {
			butter$groups = new EnumMap<>(holder.butter$facingGroups());
		}
		if ((Object) results instanceof FacingGroupsHolder holder && !holder.butter$materialIds().isEmpty()) {
			butter$materials = new EnumMap<>(holder.butter$materialIds());
		}
		if ((Object) results instanceof FacingGroupsHolder holder) {
			butter$compactMask = holder.butter$compactLayerMask();
			butter$bounds = holder.butter$geometryBounds();
			butter$lod = holder.butter$lodLevel();
		}
	}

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
