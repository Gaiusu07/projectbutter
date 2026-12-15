package com.butter.mixin.server.tags;

import com.butter.opt.server.TaggedEntity;
import com.butter.opt.server.TrackingTagSet;
import com.google.common.collect.Sets;
import java.util.HashSet;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityLookup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Gives every entity a {@link TrackingTagSet} and remembers which entity lookup holds it ({@link com.butter.opt.server.TagSelectorIndex}). */
@Mixin(Entity.class)
public abstract class EntityTagSetMixin implements TaggedEntity {
	@Unique
	private EntityLookup<?> butter$lookup;

	@Unique
	private long butter$lookupSequence;

	@Redirect(method = "<init>", at = @At(value = "INVOKE", target = "Lcom/google/common/collect/Sets;newHashSet()Ljava/util/HashSet;"), require = 0)
	private HashSet<String> butter$trackingTags() {
		com.butter.opt.server.TagSelectorIndex.trackingWorks();
		return new TrackingTagSet((Entity) (Object) this);
	}

	@Override
	public EntityLookup<?> butter$lookup() {
		return this.butter$lookup;
	}

	@Override
	public void butter$setLookup(EntityLookup<?> lookup, long sequence) {
		this.butter$lookup = lookup;
		this.butter$lookupSequence = sequence;
	}

	@Override
	public long butter$lookupSequence() {
		return this.butter$lookupSequence;
	}
}
