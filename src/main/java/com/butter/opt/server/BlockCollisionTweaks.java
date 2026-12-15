package com.butter.opt.server;

import com.butter.config.ButterConfigManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.Locale;

/**
 * Faster block collisions, after Lithium's {@code entity.collisions.movement}, with vanilla's results.
 *
 * <p><b>Resting entities.</b> A mob standing still still "falls" by gravity every tick, and vanilla
 * answers that by gathering the nearby entities and every block around the mob (36 to 64 of them).
 * When the movement is straight down, Butter first asks only the block the mob stands on, picked
 * and filtered exactly as vanilla's sweep would take it. If that block alone stops the fall to exactly
 * zero, vanilla's answer is zero whatever the other shapes are (one exact zero ends its loop), so the
 * sweep and the entity search are skipped. Any other answer goes the vanilla way.
 *
 * <p><b>Shapes that cannot touch.</b> For a block that is not a full cube (fence, wall, stairs, slab),
 * vanilla moves its shape into place (a new object) and runs a full shape intersection, even when the
 * block is plainly out of reach. Butter compares the shape's outer box with the searched box first;
 * when they do not overlap, the intersection is certainly empty and the block is dropped as vanilla
 * would drop it.
 */
public final class BlockCollisionTweaks {
	private static long restingHits;
	private static long restingMisses;
	private static long shapesSkipped;

	private BlockCollisionTweaks() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.server.fastBlockCollisions && !ServerTweaks.LITHIUM;
	}

	/** Whether a shape about to be placed at {@code (x, y, z)} lies wholly outside {@code box} (no overlap with volume). */
	public static boolean cannotTouch(VoxelShape shape, int x, int y, int z, AABB box) {
		boolean out = shape.max(Direction.Axis.X) + x <= box.minX || shape.min(Direction.Axis.X) + x >= box.maxX
			|| shape.max(Direction.Axis.Y) + y <= box.minY || shape.min(Direction.Axis.Y) + y >= box.maxY
			|| shape.max(Direction.Axis.Z) + z <= box.minZ || shape.min(Direction.Axis.Z) + z >= box.maxZ;
		if (out) {
			shapesSkipped++;
		}
		return out;
	}

	/**
	 * True when vanilla's {@code collideBoundingBox} would answer exactly {@code (0, 0, 0)} for this
	 * straight-down movement because of the block under the entity alone.
	 */
	public static boolean isResting(Level level, Entity entity, Vec3 movement) {
		if (movement.x != 0.0 || movement.z != 0.0 || !(movement.y < 0.0) || !entity.onGround() || !isEnabled()) {
			return false;
		}
		boolean hit = restsOnSupport(level, entity, movement);
		if (hit) {
			restingHits++;
		} else {
			restingMisses++;
		}
		return hit;
	}

	private static boolean restsOnSupport(Level level, Entity entity, Vec3 movement) {
		AABB box = entity.getBoundingBox();
		AABB swept = box.expandTowards(movement);
		BlockPos support = entity.mainSupportingBlockPos.orElse(null);
		int x;
		int y;
		int z;
		if (support != null) {
			x = support.getX();
			y = support.getY();
			z = support.getZ();
		} else {
			x = Mth.floor((box.minX + box.maxX) * 0.5);
			y = Mth.floor(box.minY - 1.0E-7);
			z = Mth.floor((box.minZ + box.maxZ) * 0.5);
		}

		// Vanilla's sweep (BlockCollisions) visits this range, and on its outer layer only some blocks.
		int x0 = Mth.floor(swept.minX - 1.0E-7) - 1;
		int x1 = Mth.floor(swept.maxX + 1.0E-7) + 1;
		int y0 = Mth.floor(swept.minY - 1.0E-7) - 1;
		int y1 = Mth.floor(swept.maxY + 1.0E-7) + 1;
		int z0 = Mth.floor(swept.minZ - 1.0E-7) - 1;
		int z1 = Mth.floor(swept.maxZ + 1.0E-7) + 1;
		if (x < x0 || x > x1 || y < y0 || y > y1 || z < z0 || z > z1) {
			return false;
		}
		int type = (x == x0 || x == x1 ? 1 : 0) + (y == y0 || y == y1 ? 1 : 0) + (z == z0 || z == z1 ? 1 : 0);
		if (type == 3) {
			return false;
		}
		BlockGetter chunk = level.getChunkForCollisions(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z));
		if (chunk == null) {
			return false;
		}
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, y, z);
		BlockState state = chunk.getBlockState(pos);
		if (type == 1 && !state.hasLargeCollisionShape() || type == 2 && !state.is(Blocks.MOVING_PISTON)) {
			return false;
		}
		VoxelShape shape = CollisionContext.of(entity).getCollisionShape(state, level, pos);
		VoxelShape placed;
		if (shape == Shapes.block()) {
			if (!swept.intersects(x, y, z, x + 1.0, y + 1.0, z + 1.0)) {
				return false;
			}
			placed = shape.move(pos);
		} else {
			placed = shape.move(pos);
			if (placed.isEmpty() || !Shapes.joinIsNotEmpty(placed, Shapes.create(swept), BooleanOp.AND)) {
				return false;
			}
		}
		return placed.collide(Direction.Axis.Y, box, movement.y) == 0.0;
	}

	/** What vanilla's {@code collideWithShapes} returns once the vertical axis collides to zero. */
	public static Vec3 restingResult() {
		return Vec3.ZERO.with(Direction.Axis.Y, 0.0);
	}

	public static long[] beginBench() {
		return new long[]{restingHits, restingMisses, shapesSkipped};
	}

	public static String statsText(long[] start) {
		if (ServerTweaks.LITHIUM) {
			return "Colisão com blocos -> feito pelo Lithium" + System.lineSeparator();
		}
		if (!isEnabled()) {
			return "Colisão com blocos -> desligado" + System.lineSeparator();
		}
		long hits = restingHits - start[0];
		long misses = restingMisses - start[1];
		long skipped = shapesSkipped - start[2];
		return String.format(Locale.ROOT, "Colisão com blocos -> %d varreduras evitadas (entidade parada), %d pelo caminho vanilla, %d formas descartadas sem teste caro%n",
			hits, misses, skipped);
	}
}
