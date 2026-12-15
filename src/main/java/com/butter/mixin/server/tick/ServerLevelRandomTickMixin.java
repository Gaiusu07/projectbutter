package com.butter.mixin.server.tick;

import com.butter.opt.server.RandomTickTweaks;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.profiling.Profiler;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.WritableLevelData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Random block ticks without a {@code BlockPos} per idle position, and dry weather checks that end early
 * ({@link RandomTickTweaks}). Only the per-section loop is replaced: the rest of {@code tickChunk} stays vanilla.
 */
@Mixin(ServerLevel.class)
public abstract class ServerLevelRandomTickMixin extends Level {
	protected ServerLevelRandomTickMixin(WritableLevelData data, ResourceKey<Level> dimension, RegistryAccess registryAccess,
		Holder<DimensionType> dimensionType, boolean isClientSide, boolean isDebug, long biomeZoomSeed, int maxChainedNeighborUpdates) {
		super(data, dimension, registryAccess, dimensionType, isClientSide, isDebug, biomeZoomSeed, maxChainedNeighborUpdates);
	}

	/**
	 * Vanilla asks the section whether it ticks, then picks {@code tickSpeed} positions with
	 * {@code getBlockRandomPos}. When enabled, Butter runs that loop here with the same number sequence and
	 * answers "does not tick" so vanilla's own loop is skipped.
	 */
	@WrapOperation(method = "tickChunk", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/chunk/LevelChunkSection;isRandomlyTicking()Z"))
	private boolean butter$tickSection(LevelChunkSection section, Operation<Boolean> original,
		@Local(argsOnly = true) LevelChunk chunk, @Local(argsOnly = true) int tickSpeed) {
		if (!original.call(section)) {
			return false;
		}
		if (!RandomTickTweaks.loopEnabled()) {
			return true;
		}
		LevelChunkSection[] sections = chunk.getSections();
		int index = -1;
		for (int i = 0; i < sections.length; i++) {
			if (sections[i] == section) {
				index = i;
				break;
			}
		}
		if (index < 0) {
			return true;
		}
		ServerLevel level = (ServerLevel) (Object) this;
		int minX = chunk.getPos().getMinBlockX();
		int minZ = chunk.getPos().getMinBlockZ();
		int minY = SectionPos.sectionToBlockCoord(chunk.getSectionYFromSectionIndex(index));
		ProfilerFiller profiler = Profiler.get();
		int ticked = 0;
		for (int i = 0; i < tickSpeed; i++) {
			// Same step as Level.getBlockRandomPos(minX, minY, minZ, 15).
			this.randValue = this.randValue * 3 + 1013904223;
			int bits = this.randValue >> 2;
			int x = bits & 15;
			int y = bits >> 16 & 15;
			int z = bits >> 8 & 15;
			profiler.push("randomTick");
			BlockState state = section.getBlockState(x, y, z);
			BlockPos pos = null;
			if (state.isRandomlyTicking()) {
				pos = new BlockPos(minX + x, minY + y, minZ + z);
				state.randomTick(level, pos, this.random);
			}
			FluidState fluid = state.getFluidState();
			if (fluid.isRandomlyTicking()) {
				if (pos == null) {
					pos = new BlockPos(minX + x, minY + y, minZ + z);
				}
				fluid.randomTick(level, pos, this.random);
			}
			if (pos != null) {
				ticked++;
			}
			profiler.pop();
		}
		RandomTickTweaks.section(ticked, Math.max(tickSpeed, 0) - ticked);
		return false;
	}

	/**
	 * Without rain only freezing can happen, and {@code Biome.shouldFreeze} needs water at the surface. When
	 * the surface is not water, vanilla's biome and temperature lookups lead to nothing.
	 */
	@Inject(method = "tickPrecipitation", at = @At("HEAD"), cancellable = true)
	private void butter$dryWeather(BlockPos pos, CallbackInfo ci) {
		if (!RandomTickTweaks.weatherEnabled() || this.isRaining()) {
			return;
		}
		BlockPos surface = this.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, pos).below();
		if (!this.getFluidState(surface).is(Fluids.WATER)) {
			RandomTickTweaks.weatherSkip();
			ci.cancel();
		}
	}
}
