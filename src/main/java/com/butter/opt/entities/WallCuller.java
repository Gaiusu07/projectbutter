package com.butter.opt.entities;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.mixin.entities.EntityRendererCullAccessor;
import com.butter.opt.modpack.ModCompatDetector;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Entities and block entities behind walls are not drawn, even in the same open area as the camera (a farm behind
 * the barn's wall, a storage room next door), which {@link EntityOcclusionCuller} cannot tell: it works by whole
 * chunk sections. Only drawing is skipped; they tick, sound and collide as always.
 *
 * <p>Left alone: what {@link EntitySafety} keeps, what shows through walls (name tags, text displays), what draws
 * beyond its own box (leads, beams, renderers with a visibility rule of their own).
 *
 * <p>{@link WallOcclusion} is exact, so nothing visible is ever hidden, and a hidden one is checked again as soon
 * as it, the camera or a wall moves. Visible ones are looked at less and less often while they stay visible, and
 * only for a moment per frame, since finding nothing to hide is the case that costs the most and saves nothing.
 */
public final class WallCuller {
	private static final WallCuller INSTANCE = new WallCuller();
	/** The margin the game itself puts around an entity's box before testing it. */
	private static final double ENTITY_MARGIN = 0.5;
	/** How far something may move before its answer is worked out again. */
	private static final double MOVE_MARGIN = 0.1;
	private static final double MAX_SIZE = 8.0;
	private static final int GLOBAL_RENDERER_DISTANCE = 256;
	private static final long FIRST_WAIT_NANOS = 60_000_000L;
	private static final long LONGEST_WAIT_NANOS = 480_000_000L;
	/** Time per frame for looking at visible ones. */
	private static final long BUDGET_NANOS = 100_000L;

	private final WallOcclusion occlusion = new WallOcclusion();
	private final ParticleCells particles = new ParticleCells(occlusion);
	private final Map<Class<?>, Boolean> plainRenderers = new IdentityHashMap<>();
	private final Map<BlockEntityType<?>, BlockEntityCullBox> boxes = new IdentityHashMap<>();
	private boolean tripped;
	private boolean ready;
	private long now;
	private long spent;

	private long tests;
	private long testNanos;
	private long entitiesHidden;
	private long blockEntitiesHidden;

	private WallCuller() {
		ButterConfigManager.addListener(ignored -> tripped = false);
	}

	public static WallCuller getInstance() {
		return INSTANCE;
	}

	/** Render thread, before the frame's entities and block entities are gathered. */
	public void beginFrame(ClientLevel level, Vec3 cam) {
		ready = false;
		spent = 0L;
		ButterConfig config = ButterConfigManager.get();
		if (tripped || level == null || cam == null || !config.general.modEnabled || !config.modpackEntities.wallCulling
			|| ModCompatDetector.getInstance().shouldYieldEntityCulling()
			|| ButterVulkanApi.isShaderBackendActive()) { // shader packs may draw the shadow of what is out of sight
			return;
		}
		now = System.nanoTime();
		try {
			ready = occlusion.setCamera(level, cam);
			particles.beginFrame(now);
		} catch (Throwable t) {
			trip(t);
		}
	}

	public void endFrame() {
		ready = false;
	}

	/** Main thread: solid blocks of the client's world were replaced by others that are not, or a chunk came in. */
	public void onBlocksOpened() {
		occlusion.onBlocksOpened();
	}

	/** Called for entities the game is about to draw. */
	public boolean isHidden(Entity entity, float partialTick) {
		if (!ready) {
			return false;
		}
		try {
			WallCullState state = stateOf(entity);
			if (!state.hidden && now < state.nextTestNanos) {
				return false;
			}
			EntityRenderer<?, ?> renderer = EntitySafety.isAlwaysKept(entity) ? null : boxedRenderer(entity);
			if (renderer == null) {
				state.hidden = false;
				return false;
			}
			AABB box = ((EntityRendererCullAccessor) renderer).butter$boundingBoxForCulling(entity, partialTick);
			if (box.hasNaN() || box.getSize() == 0.0) {
				return false;
			}
			boolean hidden = test(state, box.minX - ENTITY_MARGIN, box.minY - ENTITY_MARGIN, box.minZ - ENTITY_MARGIN,
				box.maxX + ENTITY_MARGIN, box.maxY + ENTITY_MARGIN, box.maxZ + ENTITY_MARGIN, MOVE_MARGIN);
			if (hidden) {
				entitiesHidden++;
			}
			return hidden;
		} catch (Throwable t) {
			trip(t);
			return false;
		}
	}

	/** Called for block entities nothing else has ruled out. */
	public boolean isHidden(BlockEntity blockEntity, BlockEntityRenderer<?, ?> renderer) {
		if (!ready) {
			return false;
		}
		try {
			WallCullState state = stateOf(blockEntity);
			if (!state.hidden && now < state.nextTestNanos) {
				return false;
			}
			if (renderer.shouldRenderOffScreen() || renderer.getViewDistance() >= GLOBAL_RENDERER_DISTANCE
				|| BlockEntityCuller.getInstance().isExcluded(blockEntity.getType())) {
				return false;
			}
			BlockEntityCullBox box = boxes.computeIfAbsent(blockEntity.getType(), WallCuller::boxOf);
			BlockPos pos = blockEntity.getBlockPos();
			boolean hidden = test(state, pos.getX() + box.minX(), pos.getY() + box.minY(), pos.getZ() + box.minZ(),
				pos.getX() + box.maxX(), pos.getY() + box.maxY(), pos.getZ() + box.maxZ(), 0.0);
			if (hidden) {
				blockEntitiesHidden++;
			}
			return hidden;
		} catch (Throwable t) {
			trip(t);
			return false;
		}
	}

	/** False when {@link #isParticleHidden} has nothing to say this frame. */
	public boolean looksAtParticles() {
		return ready && particles.isLooking();
	}

	/** Called for particles on screen; the second position is the one a tick ago. */
	public boolean isParticleHidden(double x, double y, double z, double xo, double yo, double zo, float size) {
		if (!ready) {
			return false;
		}
		try {
			return particles.isHidden(x, y, z, xo, yo, zo, size);
		} catch (Throwable t) {
			trip(t);
			return false;
		}
	}

	private boolean test(WallCullState state, double minX, double minY, double minZ, double maxX, double maxY, double maxZ, double margin) {
		if (state.hidden) {
			if (state.version == occlusion.version() && minX >= state.minX && minY >= state.minY && minZ >= state.minZ
				&& maxX <= state.maxX && maxY <= state.maxY && maxZ <= state.maxZ) {
				return true;
			}
		} else if (spent >= BUDGET_NANOS) {
			return false;
		}
		if (maxX - minX > MAX_SIZE || maxY - minY > MAX_SIZE || maxZ - minZ > MAX_SIZE) {
			state.hidden = false;
			state.nextTestNanos = now + LONGEST_WAIT_NANOS;
			return false;
		}
		state.minX = minX - margin;
		state.minY = minY - margin;
		state.minZ = minZ - margin;
		state.maxX = maxX + margin;
		state.maxY = maxY + margin;
		state.maxZ = maxZ + margin;
		long start = System.nanoTime();
		int axis = occlusion.hiddenAlong(state.minX, state.minY, state.minZ, state.maxX, state.maxY, state.maxZ, state.axis);
		long took = System.nanoTime() - start;
		tests++;
		testNanos += took;
		state.axis = axis;
		if (axis >= 0) {
			state.hidden = true;
			state.version = occlusion.version();
			state.waitNanos = 0L;
			return true;
		}
		spent += took;
		state.hidden = false;
		state.waitNanos = state.waitNanos == 0L ? FIRST_WAIT_NANOS : Math.min(LONGEST_WAIT_NANOS, state.waitNanos * 2L);
		state.nextTestNanos = now + state.waitNanos;
		return false;
	}

	private static WallCullState stateOf(Object holder) {
		WallCullState.Holder h = (WallCullState.Holder) holder;
		WallCullState state = h.butter$wallCullState();
		if (state == null) {
			state = new WallCullState();
			h.butter$setWallCullState(state);
		}
		return state;
	}

	/**
	 * Whether nothing of this entity shows when its box is behind something solid. Not so for what is drawn through walls
	 * (name tags, text displays) or away from the box (leads, beams, fishing lines, renderers the game never culls).
	 */
	boolean showsOnlyInItsBox(Entity entity) {
		return boxedRenderer(entity) != null;
	}

	private EntityRenderer<?, ?> boxedRenderer(Entity entity) {
		if (entity.shouldShowName() || entity instanceof Display.TextDisplay
			|| entity instanceof Leashable leashable && leashable.getLeashHolder() != null) {
			return null;
		}
		EntityRenderer<?, ?> renderer = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(entity);
		return renderer != null && isPlain(renderer) && ((EntityRendererCullAccessor) renderer).butter$affectedByCulling(entity) ? renderer : null;
	}

	/** Renderers that decide for themselves when they show (beams, fishing lines) may draw far from their box. */
	private boolean isPlain(EntityRenderer<?, ?> renderer) {
		Boolean plain = plainRenderers.get(renderer.getClass());
		if (plain == null) {
			try {
				plain = renderer.getClass().getMethod("shouldRender", Entity.class, Frustum.class, double.class, double.class, double.class, float.class)
					.getDeclaringClass() == EntityRenderer.class;
			} catch (NoSuchMethodException | LinkageError e) {
				plain = false;
			}
			plainRenderers.put(renderer.getClass(), plain);
		}
		return plain;
	}

	/** Where a block entity may draw. Vanilla's stay within half a block of their own, save a few. */
	private static BlockEntityCullBox boxOf(BlockEntityType<?> type) {
		net.minecraft.resources.Identifier key = net.minecraft.core.registries.BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type);
		if (key != null && "minecraft".equals(key.getNamespace())) {
			String path = key.getPath().toLowerCase(Locale.ROOT);
			if (path.contains("chest") || path.contains("shulker")) {
				return BlockEntityCullBox.COMPACT;
			}
		}
		return BlockEntityCullBox.forType(type);
	}

	private void trip(Throwable t) {
		ready = false;
		if (!tripped) {
			tripped = true;
			ButterClientMod.LOGGER.warn("[Butter] Hiding entities behind walls disabled after an error.", t);
		}
	}

	/** The world is gone. */
	public void reset() {
		ready = false;
		occlusion.reset();
		particles.clear();
	}

	/** {tests, nanoseconds in them, entities hidden, block entities hidden, particles hidden}. */
	public long[] counters() {
		return new long[] {tests, testNanos, entitiesHidden, blockEntitiesHidden, particles.hiddenCount()};
	}
}
