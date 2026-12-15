package com.butter.mixin.server.tags;

import net.minecraft.world.level.entity.EntityLookup;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(PersistentEntitySectionManager.class)
public interface EntitySectionManagerLookupAccessor {
	@Accessor("visibleEntityStorage")
	EntityLookup<?> butter$visibleEntities();
}
