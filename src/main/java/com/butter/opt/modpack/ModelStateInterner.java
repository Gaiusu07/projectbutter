package com.butter.opt.modpack;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Canonicalizes and deduplicates immutable BlockState property arrays, static vertex
 * positions, baked quad material descriptors, and precomputed per-BlockState face occlusion
 * bitmasks generated in bulk by large modpacks.
 */
public final class ModelStateInterner {
	public static final byte FLAG_SIMPLE_OPAQUE_CUBE = 0x01;
	public static final byte FLAG_FULL_SOLID_CUBE = (byte) 0x80;
	private static final int ALL_FACE_BITS = 0b0111_1110;

	private static final int MAX_ENTRIES = 65_536;
	private static final Direction[] ALL_DIRS = Direction.values();
	private static final ModelStateInterner INSTANCE = new ModelStateInterner();

	private final ConcurrentHashMap<IdentityArrayKey<Property<?>>, Property<?>[]> propertyKeyPool =
		new ConcurrentHashMap<>(4096);
	private final ConcurrentHashMap<IdentityArrayKey<Comparable<?>>, Comparable<?>[]> propertyValuePool =
		new ConcurrentHashMap<>(8192);
	private final ConcurrentHashMap<Vec3Key, Vector3fc> vertexPositionPool =
		new ConcurrentHashMap<>(16_384);
	private final ConcurrentHashMap<BakedQuad.MaterialInfo, BakedQuad.MaterialInfo> materialInfoPool =
		new ConcurrentHashMap<>(4096);
	private final ConcurrentHashMap<BlockState, Byte> stateOcclusionFlags =
		new ConcurrentHashMap<>(8192);

	private final AtomicLong internHits = new AtomicLong(0L);

	private ModelStateInterner() {
	}

	public static ModelStateInterner getInstance() {
		return INSTANCE;
	}

	public boolean isEnabled() {
		ButterConfig config = ButterConfigManager.get();
		return config.general.modEnabled
			&& config.modpackEntities.modpackAutoCompat
			&& config.modpackEntities.internImmutableModelData;
	}

	public boolean isStatePropertyInternEnabled() {
		return isEnabled() && !ModCompatDetector.getInstance().shouldYieldStateInterning();
	}

	/**
	 * Deduplicates identical {@link Property} arrays across BlockState holders.
	 */
	public Property<?>[] internPropertyKeys(Property<?>[] keys) {
		if (keys == null || keys.length == 0 || !isStatePropertyInternEnabled()) {
			return keys;
		}
		IdentityArrayKey<Property<?>> lookup = new IdentityArrayKey<>(keys);
		Property<?>[] existing = propertyKeyPool.get(lookup);
		if (existing != null) {
			internHits.incrementAndGet();
			return existing;
		}
		if (propertyKeyPool.size() < MAX_ENTRIES) {
			Property<?>[] raced = propertyKeyPool.putIfAbsent(lookup, keys);
			if (raced != null) {
				internHits.incrementAndGet();
				return raced;
			}
		}
		return keys;
	}

	/**
	 * Deduplicates identical {@link Comparable} property-value arrays across BlockState holders.
	 */
	public Comparable<?>[] internPropertyValues(Comparable<?>[] values) {
		if (values == null || values.length == 0 || !isStatePropertyInternEnabled()) {
			return values;
		}
		IdentityArrayKey<Comparable<?>> lookup = new IdentityArrayKey<>(values);
		Comparable<?>[] existing = propertyValuePool.get(lookup);
		if (existing != null) {
			internHits.incrementAndGet();
			return existing;
		}
		if (propertyValuePool.size() < MAX_ENTRIES) {
			Comparable<?>[] raced = propertyValuePool.putIfAbsent(lookup, values);
			if (raced != null) {
				internHits.incrementAndGet();
				return raced;
			}
		}
		return values;
	}

	/**
	 * Canonicalizes static vertex position vectors used across baked model quads.
	 */
	public Vector3fc internVertexPosition(Vector3fc pos) {
		if (pos == null || !isEnabled()) {
			return pos;
		}
		Vec3Key key = new Vec3Key(Float.floatToRawIntBits(pos.x()), Float.floatToRawIntBits(pos.y()), Float.floatToRawIntBits(pos.z()));
		Vector3fc existing = vertexPositionPool.get(key);
		if (existing != null) {
			internHits.incrementAndGet();
			return existing;
		}
		Vector3fc immutable = new Vector3f(pos);
		if (vertexPositionPool.size() < MAX_ENTRIES) {
			Vector3fc raced = vertexPositionPool.putIfAbsent(key, immutable);
			if (raced != null) {
				internHits.incrementAndGet();
				return raced;
			}
		}
		return immutable;
	}

	/**
	 * Canonicalizes immutable {@link BakedQuad.MaterialInfo} descriptors.
	 */
	public BakedQuad.MaterialInfo internMaterialInfo(BakedQuad.MaterialInfo info) {
		if (info == null || !isEnabled()) {
			return info;
		}
		BakedQuad.MaterialInfo existing = materialInfoPool.get(info);
		if (existing != null) {
			internHits.incrementAndGet();
			return existing;
		}
		if (materialInfoPool.size() < MAX_ENTRIES) {
			BakedQuad.MaterialInfo raced = materialInfoPool.putIfAbsent(info, info);
			if (raced != null) {
				internHits.incrementAndGet();
				return raced;
			}
		}
		return info;
	}

	public long getInternHits() {
		return internHits.get();
	}

	/**
	 * Computes and caches compact 8-bit face occlusion flags per {@link BlockState}:
	 * bit 0 = {@code isSimpleOpaqueCube}, bits 1..6 = full face occlusion in direction {@code 0..5},
	 * bit 7 = {@code isSolidRender && canOcclude}.
	 */
	public byte getOrComputeOcclusionFlags(BlockState state) {
		if (state == null) {
			return 0;
		}
		Byte cached = stateOcclusionFlags.get(state);
		if (cached != null) {
			return cached;
		}
		int flags = 0;
		boolean solidOcclude = state.isSolidRender() && state.canOcclude();
		boolean fullCollisionCube = false;
		if (solidOcclude) {
			flags |= FLAG_FULL_SOLID_CUBE & 0xFF;
			if (!state.hasBlockEntity() && state.getFluidState().isEmpty()) {
				flags |= FLAG_SIMPLE_OPAQUE_CUBE;
			}
			try {
				fullCollisionCube = state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
			} catch (Throwable ignored) {
				fullCollisionCube = false;
			}
		}
		if (solidOcclude && fullCollisionCube) {
			flags |= ALL_FACE_BITS;
		} else {
			for (int i = 0; i < ALL_DIRS.length; i++) {
				Direction dir = ALL_DIRS[i];
				try {
					var faceShape = state.getFaceOcclusionShape(dir);
					if (Block.isFaceFull(faceShape, dir) || Block.isShapeFullBlock(faceShape)) {
						flags |= (1 << (1 + i));
					}
				} catch (Throwable ignored) {
				}
			}
		}
		byte packed = (byte) flags;
		if (stateOcclusionFlags.size() < MAX_ENTRIES) {
			stateOcclusionFlags.putIfAbsent(state, packed);
		}
		return packed;
	}

	public static boolean hasFullFaceOcclusion(byte flags, int dirOrd) {
		return (flags & (1 << (1 + dirOrd))) != 0;
	}

	/**
	 * Clears baked model vertex/material pools on resource reload (F3+T) without disturbing
	 * registered {@code BlockState} property arrays.
	 */
	public void clearModelPools() {
		vertexPositionPool.clear();
		materialInfoPool.clear();
		stateOcclusionFlags.clear();
	}

	public void clear() {
		propertyKeyPool.clear();
		propertyValuePool.clear();
		clearModelPools();
	}

	private static final class IdentityArrayKey<T> {
		private final T[] array;
		private final int hash;

		private IdentityArrayKey(T[] array) {
			this.array = array;
			int h = 1;
			for (T element : array) {
				h = 31 * h + System.identityHashCode(element);
			}
			this.hash = h;
		}

		@Override
		public int hashCode() {
			return hash;
		}

		@Override
		public boolean equals(Object obj) {
			if (this == obj) {
				return true;
			}
			if (!(obj instanceof IdentityArrayKey<?> other)) {
				return false;
			}
			if (this.array == other.array) {
				return true;
			}
			if (this.array.length != other.array.length) {
				return false;
			}
			for (int i = 0; i < this.array.length; i++) {
				if (this.array[i] != other.array[i]) {
					return false;
				}
			}
			return true;
		}
	}

	private record Vec3Key(int xBits, int yBits, int zBits) {
	}
}
