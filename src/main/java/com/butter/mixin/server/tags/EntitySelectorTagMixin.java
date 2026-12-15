package com.butter.mixin.server.tags;

import com.butter.opt.server.TagSelector;
import com.butter.opt.server.TagSelectorIndex;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A tagged selector without a volume looks only at the entities with that tag ({@link TagSelectorIndex}). */
@Mixin(EntitySelector.class)
public abstract class EntitySelectorTagMixin implements TagSelector {
	@Shadow
	@Final
	private EntityTypeTest<Entity, ?> type;

	@Shadow
	@Final
	private int maxResults;

	@Shadow
	@Final
	private java.util.function.BiConsumer<net.minecraft.world.phys.Vec3, List<? extends Entity>> order;

	@Unique
	private String butter$requiredTag;

	@Unique
	private net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<?>> butter$requiredTypeTag;

	@Inject(method = "addEntities", at = @At("HEAD"), cancellable = true, require = 0)
	private void butter$indexedTag(List<Entity> result, ServerLevel level, AABB absoluteAABB, Predicate<Entity> predicate, CallbackInfo ci) {
		if (absoluteAABB != null || (this.butter$requiredTag == null && this.butter$requiredTypeTag == null && !(this.type instanceof net.minecraft.world.entity.EntityType<?>)) || !TagSelectorIndex.isEnabled()) {
			return;
		}
		int limit = this.order == EntitySelector.ORDER_ARBITRARY ? this.maxResults : Integer.MAX_VALUE;
		if (result.size() >= limit) {
			ci.cancel();
			return;
		}
		if (TagSelectorIndex.addEntities(level, this.butter$requiredTag, this.butter$requiredTypeTag, this.type, predicate, result, limit)) {
			ci.cancel();
		}
	}

	@Override
	public net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<?>> butter$requiredTypeTag() {
		return this.butter$requiredTypeTag;
	}

	@Override
	public void butter$setRequiredTypeTag(net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<?>> tag) {
		this.butter$requiredTypeTag = tag;
	}

	@Override
	public String butter$requiredTag() {
		return this.butter$requiredTag;
	}

	@Override
	public void butter$setRequiredTag(String tag) {
		this.butter$requiredTag = tag;
	}
}
