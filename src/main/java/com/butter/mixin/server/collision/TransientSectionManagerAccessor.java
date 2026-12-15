package com.butter.mixin.server.collision;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.TransientEntitySectionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(TransientEntitySectionManager.class)
public interface TransientSectionManagerAccessor {
	@Accessor("sectionStorage")
	EntitySectionStorage<Entity> butter$sectionStorage();
}
