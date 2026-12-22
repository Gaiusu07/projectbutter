package com.butter.opt.chunk.mesh;

import com.butter.config.ButterConfigManager;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;

import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;

/**
 * Two kinds of faces vanilla meshes although nothing can show them.
 *
 * <p><b>Fluid surfaces under a ceiling</b> (Sodium's hidden fluid culling). A still fluid sits
 * 0.11 below the top of its block, so vanilla keeps its surface whenever the block above is not
 * the same fluid, even a solid ceiling: through that thin gap the surface can be seen from the
 * side. Following Sodium, the gap is walked through the neighbouring blocks of the same still fluid
 * up to two blocks away; the surface is hidden only when every way out ends at a solid block or a
 * block full of the same fluid, nothing above any of them lets light in, and vanilla would not draw
 * the surface's underside either (so the view from under the water is unchanged).
 *
 * <p><b>Seams between identical stacked blocks.</b> Glass panes and bars draw the top and bottom
 * of every post and arm with no {@code cullface}, so a pane on a pane keeps two caps face to face
 * at the seam (bars keep four). Their block already says those faces are hidden:
 * {@code IronBarsBlock.skipRendering} answers true for a bars/pane block above or below. Here a
 * face lying in the seam plane is skipped when the block across the seam is the very same state
 * (so the same shape mirrors it exactly) and the block's own {@code skipRendering} agrees.
 */
public final class LeanMeshCulling {
	private static final int RADIUS = 2;
	private static final float SEAM_EPSILON = 0.01f;
	public static final int SEAM_UP = 1;
	public static final int SEAM_DOWN = 2;

	private static final LongAdder FLUID_TESTED = new LongAdder();
	private static final LongAdder FLUID_HIDDEN = new LongAdder();
	private static final LongAdder SEAM_FACES = new LongAdder();

	private static final ThreadLocal<Walk> WALK = ThreadLocal.withInitial(Walk::new);

	private LeanMeshCulling() {
	}

	private static final class Walk {
		final int[] stack = new int[2 * (2 * RADIUS + 1) * (2 * RADIUS + 1)];
		final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		int visited;
		int size;
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.vulkanChunk.leanMeshCulling;
	}

	// ---- fluids -------------------------------------------------------------------------------

	/**
	 * True when the surface of the still fluid at {@code pos} lies under a solid block and can not
	 * be seen from anywhere.
	 */
	public static boolean isFluidSurfaceHidden(BlockAndTintGetter level, BlockPos pos, FluidState fluid) {
		Walk walk = WALK.get();
		if (!fluid.isSource() || !level.getBlockState(walk.cursor.set(pos.getX(), pos.getY() + 1, pos.getZ())).isSolidRender() || !isEnabled()) {
			return false;
		}
		FLUID_TESTED.increment();
		walk.visited = 0;
		walk.size = 0;
		Fluid type = fluid.getType();
		if (opens(level, pos, type, walk, 0, 0)) {
			return false;
		}
		while (walk.size > 0) {
			int dz = walk.stack[--walk.size];
			int dx = walk.stack[--walk.size];
			if ((dx < RADIUS && opens(level, pos, type, walk, dx + 1, dz))
				|| (dx > -RADIUS && opens(level, pos, type, walk, dx - 1, dz))
				|| (dz < RADIUS && opens(level, pos, type, walk, dx, dz + 1))
				|| (dz > -RADIUS && opens(level, pos, type, walk, dx, dz - 1))) {
				return false;
			}
		}
		// Vanilla draws the underside when anything around the block above is open; keep it then.
		if (fluid.shouldRenderBackwardUpFace(level, pos.above())) {
			return false;
		}
		FLUID_HIDDEN.increment();
		return true;
	}

	/** Visits one column of the gap; true when the surface can be seen through it. */
	private static boolean opens(BlockAndTintGetter level, BlockPos origin, Fluid type, Walk walk, int dx, int dz) {
		int bit = 1 << ((dx + RADIUS) + (dz + RADIUS) * (2 * RADIUS + 1));
		if ((walk.visited & bit) != 0) {
			return false;
		}
		walk.visited |= bit;
		BlockPos.MutableBlockPos cursor = walk.cursor;
		BlockState here = level.getBlockState(cursor.setWithOffset(origin, dx, 0, dz));
		if (here.isSolidRender()) {
			return false;
		}
		if (!here.getFluidState().isSourceOfType(type)) {
			return true;
		}
		BlockState above = level.getBlockState(cursor.move(Direction.UP));
		if (above.getFluidState().isSourceOfType(type)) {
			return false;
		}
		if (!above.isSolidRender()) {
			return true;
		}
		walk.stack[walk.size++] = dx;
		walk.stack[walk.size++] = dz;
		return false;
	}

	// ---- seams --------------------------------------------------------------------------------

	/** Which seams of {@code state} face an identical block that the block says hides them. */
	public static int seams(BlockState state, BlockState above, BlockState below) {
		int seams = 0;
		if (above == state && state.skipRendering(above, Direction.UP)) {
			seams |= SEAM_UP;
		}
		if (below == state && state.skipRendering(below, Direction.DOWN)) {
			seams |= SEAM_DOWN;
		}
		return seams;
	}

	/** True when the face lies flat in one of the given seam planes. */
	public static boolean onSeam(BakedQuad quad, int seams) {
		Direction dir = quad.direction();
		if (dir != Direction.UP && dir != Direction.DOWN) {
			return false;
		}
		float y = quad.position0().y();
		for (int i = 1; i < 4; i++) {
			if (Math.abs(quad.position(i).y() - y) > SEAM_EPSILON) {
				return false;
			}
		}
		boolean hit = ((seams & SEAM_UP) != 0 && y >= 1.0f - SEAM_EPSILON && y <= 1.0f + SEAM_EPSILON)
			|| ((seams & SEAM_DOWN) != 0 && y >= -SEAM_EPSILON && y <= SEAM_EPSILON);
		if (hit) {
			SEAM_FACES.increment();
		}
		return hit;
	}

	public static String statsText() {
		if (!isEnabled()) {
			return "Malha enxuta -> desligada" + System.lineSeparator();
		}
		long tested = FLUID_TESTED.sum();
		return String.format(Locale.ROOT,
			"Malha enxuta -> %d superfícies de fluido escondidas (de %d sob teto) | %d faces de emenda cortadas (painéis/grades)%n",
			FLUID_HIDDEN.sum(), tested, SEAM_FACES.sum());
	}
}
