package com.butter.opt.server;

import com.butter.config.ButterConfigManager;
import com.butter.mixin.server.pathing.PathNavigationRegionAccessor;
import com.butter.mixin.server.pathing.WalkNodeEvaluatorInvoker;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.EmptyLevelChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.pathfinder.PathType;

import java.util.Locale;
import java.util.function.Predicate;

/**
 * Faster mob pathfinding, after Lithium's {@code ai.pathing}, with vanilla's results.
 *
 * <p><b>Path type per block state.</b> In 26.3 the path type of a block ({@code getPathTypeFromState})
 * depends only on the block state and on block tags. Butter computes it once per state and keeps it on
 * the state; the cache is dropped whenever tags are bound again (datapack reload, joining a server).
 * The computation runs vanilla's own method on a one-block world, so mods that add checks there (like
 * FrozenLib's tag) are kept; if a mod makes it read any other block, that state is never cached.
 *
 * <p><b>Neighbor check per chunk section.</b> For every walkable node, vanilla looks at the path type
 * of 24 blocks around it to find cactus, fire, lava, water or other hazards next to it. When those
 * blocks all lie in one chunk section and the section's palette holds no state that is a hazard as a
 * neighbor, the answer is known without looking: the node stays walkable. Otherwise vanilla's check runs.
 */
public final class PathTweaks {
	private static volatile int tagEpoch;

	private static long stateHits;
	private static long sectionSkips;
	private static long neighborFallbacks;

	private static final Predicate<BlockState> HAZARD_NEIGHBOR = PathTweaks::mayBeHazardNeighbor;

	private PathTweaks() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.server.fastPathfinding && !ServerTweaks.LITHIUM;
	}

	public static void tagsChanged() {
		tagEpoch++;
	}

	/** What a state means to pathfinding. {@code type == null}: depends on more than the state. */
	public record Info(int epoch, PathType type, boolean hazardNeighbor) {
	}

	public static Info info(BlockState state) {
		PathStateCache cache = (PathStateCache) (Object) state;
		Info info = cache.butter$pathInfo();
		int epoch = tagEpoch;
		if (info != null && info.epoch == epoch) {
			return info;
		}
		PathType type;
		try {
			type = WalkNodeEvaluatorInvoker.butter$getPathTypeFromState(new OneBlock(state), OneBlock.POS);
		} catch (OneBlock.Escaped e) {
			type = null;
		}
		info = new Info(epoch, type, type == null || isHazardNeighbor(type));
		cache.butter$setPathInfo(info);
		return info;
	}

	/** A cached path type, or null when the state must go through vanilla's code. */
	public static PathType cachedType(BlockState state) {
		PathType type = info(state).type;
		if (type != null) {
			stateHits++;
		}
		return type;
	}

	/** The cases {@code WalkNodeEvaluator.checkNeighbourBlocks} turns into a "next to a hazard" type. */
	private static boolean isHazardNeighbor(PathType type) {
		return type == PathType.DAMAGING || type == PathType.FIRE || type == PathType.LAVA
			|| type == PathType.WATER || type == PathType.DAMAGE_CAUTIOUS;
	}

	private static boolean mayBeHazardNeighbor(BlockState state) {
		return info(state).hazardNeighbor;
	}

	/** True when the 24 neighbors of (x, y, z) surely hold no hazard, so vanilla would return the input type. */
	public static boolean neighborsSurelySafe(CollisionGetter getter, int x, int y, int z) {
		if (!(getter instanceof PathNavigationRegion region)) {
			return false;
		}
		int lx = x & 15;
		int ly = y & 15;
		int lz = z & 15;
		if (lx == 0 || lx == 15 || ly == 0 || ly == 15 || lz == 0 || lz == 15) {
			neighborFallbacks++;
			return false;
		}
		PathNavigationRegionAccessor accessor = (PathNavigationRegionAccessor) region;
		if (accessor.butter$level().isDebug()) {
			return false;
		}
		ChunkAccess[][] chunks = accessor.butter$chunks();
		int cx = (x >> 4) - accessor.butter$centerX();
		int cz = (z >> 4) - accessor.butter$centerZ();
		if (cx < 0 || cx >= chunks.length || cz < 0 || cz >= chunks[cx].length) {
			neighborFallbacks++;
			return false;
		}
		ChunkAccess chunk = chunks[cx][cz];
		if (!(chunk instanceof LevelChunk) || chunk instanceof EmptyLevelChunk) {
			neighborFallbacks++;
			return false;
		}
		int index = chunk.getSectionIndex(y);
		LevelChunkSection[] sections = chunk.getSections();
		if (index < 0 || index >= sections.length) {
			neighborFallbacks++;
			return false;
		}
		LevelChunkSection section = sections[index];
		if (section.hasOnlyAir() || !section.maybeHas(HAZARD_NEIGHBOR)) {
			sectionSkips++;
			return true;
		}
		neighborFallbacks++;
		return false;
	}

	public static long[] beginBench() {
		return new long[]{stateHits, sectionSkips, neighborFallbacks};
	}

	public static String statsText(long[] start) {
		if (ServerTweaks.LITHIUM) {
			return "Pathfinding -> feito pelo Lithium" + System.lineSeparator();
		}
		if (!isEnabled()) {
			return "Pathfinding -> desligado" + System.lineSeparator();
		}
		long skips = sectionSkips - start[1];
		long fallbacks = neighborFallbacks - start[2];
		long total = skips + fallbacks;
		return String.format(Locale.ROOT, "Pathfinding -> %d tipos de bloco pelo cache do estado, vizinhos pulados por seção em %d de %d nós (%.0f%%)%n",
			stateHits - start[0], skips, total, total == 0 ? 0.0 : skips * 100.0 / total);
	}

	/** A world holding one block; reading anything else means the path type depends on more than the state. */
	private static final class OneBlock implements BlockGetter {
		static final BlockPos POS = BlockPos.ZERO;

		private final BlockState state;

		OneBlock(BlockState state) {
			this.state = state;
		}

		@Override
		public BlockState getBlockState(BlockPos pos) {
			if (!POS.equals(pos)) {
				throw Escaped.INSTANCE;
			}
			return this.state;
		}

		@Override
		public FluidState getFluidState(BlockPos pos) {
			if (!POS.equals(pos)) {
				throw Escaped.INSTANCE;
			}
			return this.state.getFluidState();
		}

		@Override
		public BlockEntity getBlockEntity(BlockPos pos) {
			throw Escaped.INSTANCE;
		}

		@Override
		public int getHeight() {
			throw Escaped.INSTANCE;
		}

		@Override
		public int getMinY() {
			throw Escaped.INSTANCE;
		}

		static final class Escaped extends RuntimeException {
			static final Escaped INSTANCE = new Escaped();

			private Escaped() {
				super(null, null, false, false);
			}
		}
	}

	public static boolean isOneBlock(BlockGetter getter) {
		return getter instanceof OneBlock;
	}
}
