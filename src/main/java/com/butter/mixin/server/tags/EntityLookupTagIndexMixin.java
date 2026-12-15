package com.butter.mixin.server.tags;

import com.butter.opt.server.TagIndexedLookup;
import com.butter.opt.server.TaggedEntity;
import com.butter.opt.server.TrackingTagSet;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntityLookup;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keeps the entities of each lookup grouped by scoreboard tag, in step with add and remove ({@link com.butter.opt.server.TagSelectorIndex}). */
@Mixin(EntityLookup.class)
public abstract class EntityLookupTagIndexMixin<T extends EntityAccess> implements TagIndexedLookup {
	@Unique
	private static long butter$nextSequence = 1L;

	@Shadow
	@Final
	private Map<UUID, T> byUuid;

	@Unique
	private final Map<String, Set<Entity>> butter$byTag = new Object2ObjectOpenHashMap<>();

	@Unique
	private final Map<net.minecraft.world.entity.EntityType<?>, Set<Entity>> butter$byType = new it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap<>();

	@Unique
	private static final Entity[] BUTTER$NONE = new Entity[0];

	/** Ordered copies of the groups above, keyed by tag (String) or type; dropped when the group changes. */
	@Unique
	private final Map<Object, Entity[]> butter$ordered = new java.util.HashMap<>();

	@Unique
	private Entity[] butter$orderedOf(Object key, Set<Entity> group) {
		if (group == null || group.isEmpty()) {
			return BUTTER$NONE;
		}
		Entity[] cached = this.butter$ordered.get(key);
		if (cached == null) {
			cached = group.toArray(BUTTER$NONE);
			java.util.Arrays.sort(cached, (a, b) -> Long.compare(((TaggedEntity) a).butter$lookupSequence(), ((TaggedEntity) b).butter$lookupSequence()));
			this.butter$ordered.put(key, cached);
		}
		return cached;
	}

	@Override
	public Entity[] butter$taggedOrdered(String tag) {
		return this.butter$orderedOf(tag, this.butter$byTag.get(tag));
	}

	@Override
	public Entity[] butter$ofTypeOrdered(net.minecraft.world.entity.EntityType<?> type) {
		return this.butter$orderedOf(type, this.butter$byType.get(type));
	}

	@Inject(method = "add", at = @At("TAIL"))
	private void butter$indexAdd(T entity, CallbackInfo ci) {
		if (!(entity instanceof Entity e) || this.byUuid.get(e.getUUID()) != e) {
			return;
		}
		((TaggedEntity) e).butter$setLookup((EntityLookup<?>) (Object) this, butter$nextSequence++);
		this.butter$byType.computeIfAbsent(e.getType(), t -> new ReferenceOpenHashSet<>()).add(e);
		this.butter$ordered.remove(e.getType());
		if (e.entityTags() instanceof TrackingTagSet) {
			for (String tag : e.entityTags()) {
				this.butter$tagAdded(e, tag);
			}
		}
	}

	@Inject(method = "remove", at = @At("TAIL"))
	private void butter$indexRemove(T entity, CallbackInfo ci) {
		if (!(entity instanceof Entity e) || ((TaggedEntity) e).butter$lookup() != (Object) this) {
			return;
		}
		for (String tag : e.entityTags()) {
			this.butter$tagRemoved(e, tag);
		}
		this.butter$ordered.remove(e.getType());
		Set<Entity> sameType = this.butter$byType.get(e.getType());
		if (sameType != null && sameType.remove(e) && sameType.isEmpty()) {
			this.butter$byType.remove(e.getType());
		}
		((TaggedEntity) e).butter$setLookup(null, 0L);
	}

	@Override
	public Set<Entity> butter$ofType(net.minecraft.world.entity.EntityType<?> type) {
		return this.butter$byType.get(type);
	}

	@Override
	public Set<Entity> butter$tagged(String tag) {
		return this.butter$byTag.get(tag);
	}

	@Override
	public void butter$tagAdded(Entity entity, String tag) {
		this.butter$ordered.remove(tag);
		this.butter$byTag.computeIfAbsent(tag, t -> new ReferenceOpenHashSet<>()).add(entity);
	}

	@Override
	public void butter$tagRemoved(Entity entity, String tag) {
		this.butter$ordered.remove(tag);
		Set<Entity> set = this.butter$byTag.get(tag);
		if (set != null && set.remove(entity) && set.isEmpty()) {
			this.butter$byTag.remove(tag);
		}
	}
}
