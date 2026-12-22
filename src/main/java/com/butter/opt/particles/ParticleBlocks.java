package com.butter.opt.particles;

import com.butter.config.ButterConfigManager;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * What particles ask the world about, every tick and every frame, answered cheaply: whether anything is in the way,
 * and whether light read earlier still holds.
 */
public final class ParticleBlocks {
	/** The slack and the ring of neighbours the game itself adds when it looks for collisions. */
	private static final double EPSILON = 1.0E-7;

	private static volatile int lightVersion = 1;

	private ParticleBlocks() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.modpackEntities.fastParticles && RenderSystem.isOnRenderThread();
	}

	/** Changes whenever light read before may no longer be right somewhere. */
	public static int lightVersion() {
		return lightVersion;
	}

	/** Light, blocks or chunks of the client's world changed. Main thread. */
	public static void onLightChanged() {
		int next = lightVersion + 1;
		lightVersion = next == 0 ? 1 : next;
	}

	/**
	 * Whether every block the game would look at is one it would find nothing in, so the move goes through as it is.
	 * Follows {@code BlockCollisions}: the blocks the box touches, plus a ring around them where only oversized
	 * shapes (fences) and moving pistons count. Anything but air inside is left to the game.
	 */
	public static boolean isPathClear(Level level, AABB box, Vec3 move) {
		int x0 = floor(Math.min(box.minX, box.minX + move.x) - EPSILON) - 1;
		int y0 = floor(Math.min(box.minY, box.minY + move.y) - EPSILON) - 1;
		int z0 = floor(Math.min(box.minZ, box.minZ + move.z) - EPSILON) - 1;
		int x1 = floor(Math.max(box.maxX, box.maxX + move.x) + EPSILON) + 1;
		int y1 = floor(Math.max(box.maxY, box.maxY + move.y) + EPSILON) + 1;
		int z1 = floor(Math.max(box.maxZ, box.maxZ + move.z) + EPSILON) + 1;
		if (x1 - x0 > 16 || y1 - y0 > 16 || z1 - z0 > 16) {
			return false;
		}
		for (int cz = z0 >> 4; cz <= z1 >> 4; cz++) {
			for (int cx = x0 >> 4; cx <= x1 >> 4; cx++) {
				if (!(level.getChunk(cx, cz, ChunkStatus.FULL, false) instanceof LevelChunk chunk)) {
					return false;
				}
				for (int cy = y0 >> 4; cy <= y1 >> 4; cy++) {
					int index = level.getSectionIndexFromSectionY(cy);
					if (index < 0 || index >= chunk.getSectionsCount()) {
						continue;
					}
					LevelChunkSection section = chunk.getSection(index);
					if (!section.hasOnlyAir() && !isClear(section, cx << 4, cy << 4, cz << 4, x0, y0, z0, x1, y1, z1)) {
						return false;
					}
				}
			}
		}
		return true;
	}

	private static boolean isClear(LevelChunkSection section, int baseX, int baseY, int baseZ, int x0, int y0, int z0, int x1, int y1, int z1) {
		int toX = Math.min(x1, baseX + 15);
		int toY = Math.min(y1, baseY + 15);
		int toZ = Math.min(z1, baseZ + 15);
		for (int y = Math.max(y0, baseY); y <= toY; y++) {
			int edgesY = y == y0 || y == y1 ? 1 : 0;
			for (int z = Math.max(z0, baseZ); z <= toZ; z++) {
				int edgesYZ = edgesY + (z == z0 || z == z1 ? 1 : 0);
				for (int x = Math.max(x0, baseX); x <= toX; x++) {
					int edges = edgesYZ + (x == x0 || x == x1 ? 1 : 0);
					if (edges == 3) {
						continue;
					}
					BlockState state = section.getBlockState(x & 15, y & 15, z & 15);
					if (state.isAir()) {
						continue;
					}
					if (edges == 0 || edges == 1 && state.hasLargeCollisionShape() || edges == 2 && state.is(Blocks.MOVING_PISTON)) {
						return false;
					}
				}
			}
		}
		return true;
	}

	private static int floor(double v) {
		int i = (int) v;
		return v < i ? i - 1 : i;
	}
}
