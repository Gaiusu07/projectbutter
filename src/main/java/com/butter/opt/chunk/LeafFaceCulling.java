package com.butter.opt.chunk;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.opt.chunk.mesh.ButterSectionSlice;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Settings that change the geometry built for sections (leaf faces, facing groups, hidden faces, lighting of mod
 * models). When one changes, every section is rebuilt so the world never mixes old and new meshes.
 *
 * Leaf modes: OFF draws every face between leaves (vanilla fancy). FAST hides all of them, so a
 * canopy is a hollow shell and the trunk shows through the outer cutout. SMART hides a face between
 * two leaves only when a third leaf (or an opaque block) is right behind the neighbour: the first
 * two layers of a canopy are drawn, so its holes show leaves instead of the trunk, and everything
 * deeper (most of a big canopy) is gone.
 */
public final class LeafFaceCulling {
	public static final int MODE_OFF = 0;
	public static final int MODE_SMART = 1;
	public static final int MODE_FAST = 2;
	private static final Direction[] DIRS = Direction.values();

	/** Read on chunk build workers for every leaf face; plain volatile flags. */
	public static volatile boolean enabled = false;
	public static volatile int mode = MODE_OFF;
	/** The other settings that shape a mesh, as {@link #shapeOf} packs them. */
	private static int shape;
	private static boolean installed = false;

	private LeafFaceCulling() {
	}

	public static synchronized void install() {
		if (installed) {
			return;
		}
		installed = true;
		apply(ButterConfigManager.get(), false);
		ButterConfigManager.addListener(config -> apply(config, true));
	}

	/**
	 * Smart mode, Butter's mesher: whether the face of {@code state} towards {@code neighbor} (both
	 * leaves) is two leaves deep. A second neighbour outside the slice keeps the face (more faces,
	 * never a hole).
	 */
	public static boolean smartHidden(ButterSectionSlice slice, int idx, BlockState state, BlockState neighbor, int dirOrd) {
		if (mode != MODE_SMART || !(neighbor.getBlock() instanceof LeavesBlock) || !(state.getBlock() instanceof LeavesBlock)) {
			return false;
		}
		Direction dir = DIRS[dirOrd];
		int size = ButterSectionSlice.BOX_SIZE;
		int lx = idx % size + 2 * dir.getStepX();
		int lz = (idx / size) % size + 2 * dir.getStepZ();
		int ly = idx / ButterSectionSlice.BOX_PLANE + 2 * dir.getStepY();
		if (lx < 0 || lz < 0 || ly < 0 || lx >= size || lz >= size || ly >= size) {
			return false;
		}
		BlockState behind = slice.blockStates[ly * ButterSectionSlice.BOX_PLANE + lz * size + lx];
		return behind != null && (behind.getBlock() instanceof LeavesBlock || behind.isSolidRender());
	}

	private static int shapeOf(ButterConfig config) {
		int bits = 1;
		bits = bits << 1 | (config.visibility.directionalFaceCulling ? 1 : 0);
		bits = bits << 1 | (config.vulkanChunk.leanMeshCulling ? 1 : 0);
		bits = bits << 1 | (config.vulkanChunk.omitOccludedConnectedFaces ? 1 : 0);
		bits = bits << 1 | (config.vulkanChunk.opaqueTranslucentToSolid ? 1 : 0);
		bits = bits << 1 | (config.vulkanChunk.fastPrimitiveCubeMesher ? 1 : 0);
		return bits << 1 | (config.vulkanChunk.frapiButterLighting ? 1 : 0);
	}

	private static void apply(ButterConfig config, boolean rebuildOnChange) {
		int leaves = config.general.modEnabled ? config.visibility.leafCullingMode : MODE_OFF;
		int newShape = config.general.modEnabled ? shapeOf(config) : 0;
		boolean changed = leaves != mode || newShape != shape;
		mode = leaves;
		enabled = leaves == MODE_FAST;
		shape = newShape;
		if (changed && rebuildOnChange) {
			Minecraft mc = Minecraft.getInstance();
			if (mc != null) {
				mc.execute(() -> {
					if (mc.levelExtractor != null && mc.level != null) {
						com.butter.opt.chunk.cache.SectionMeshCache.rebuildAll(mc);
					}
				});
			}
		}
	}
}
