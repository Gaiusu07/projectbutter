package com.butter.mixin.server.poi;

import com.butter.opt.server.PoiColumns;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.storage.SectionStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Optional;

/**
 * Per loaded chunk column, a mask of which sections exist ({@link com.butter.opt.server.PoiTweaks}).
 * The storage map is only written by {@code getOrCreate} and by loading a column, and never shrinks.
 */
@Mixin(SectionStorage.class)
public abstract class SectionStorageColumnsMixin<R, P> implements PoiColumns<R> {
	@Shadow
	@Final
	protected LevelHeightAccessor levelHeightAccessor;

	@Shadow
	protected abstract Optional<R> get(long key);

	@Unique
	private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<long[]> butter$masks = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();

	@Unique
	private final LongOpenHashSet butter$loaded = new LongOpenHashSet();

	@WrapOperation(method = {"getOrCreate", "unpackChunk(Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/chunk/storage/SectionStorage$PackedChunk;)V"},
		at = @At(value = "INVOKE", target = "Lit/unimi/dsi/fastutil/longs/Long2ObjectMap;put(JLjava/lang/Object;)Ljava/lang/Object;"))
	private Object butter$trackPut(Long2ObjectMap<Object> map, long key, Object value, Operation<Object> original) {
		Object previous = original.call(map, key, value);
		int index = SectionPos.y(key) - this.levelHeightAccessor.getMinSectionY();
		int count = this.levelHeightAccessor.getSectionsCount();
		if (index >= 0 && index < count) {
			long column = ChunkPos.pack(SectionPos.x(key), SectionPos.z(key));
			long[] mask = this.butter$masks.get(column);
			if (mask == null) {
				mask = new long[(count + 63) >>> 6];
				this.butter$masks.put(column, mask);
			}
			long bit = 1L << (index & 63);
			boolean present = value instanceof Optional<?> optional && optional.isPresent();
			if (present) {
				mask[index >>> 6] |= bit;
			} else {
				mask[index >>> 6] &= ~bit;
			}
		}
		return previous;
	}

	@Inject(method = "unpackChunk(Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/chunk/storage/SectionStorage$PackedChunk;)V", at = @At("RETURN"))
	private void butter$columnLoaded(CallbackInfo ci, @Local(argsOnly = true) ChunkPos pos) {
		this.butter$loaded.add(pos.pack());
	}

	@Override
	public long[] butter$columnMask(int chunkX, int chunkZ) {
		long column = ChunkPos.pack(chunkX, chunkZ);
		if (!this.butter$loaded.contains(column)) {
			return null;
		}
		long[] mask = this.butter$masks.get(column);
		if (mask == null) {
			mask = new long[(this.levelHeightAccessor.getSectionsCount() + 63) >>> 6];
			this.butter$masks.put(column, mask);
		}
		return mask;
	}

	@Override
	public int butter$minSectionY() {
		return this.levelHeightAccessor.getMinSectionY();
	}

	@Override
	public Optional<R> butter$section(long sectionKey) {
		return this.get(sectionKey);
	}
}
