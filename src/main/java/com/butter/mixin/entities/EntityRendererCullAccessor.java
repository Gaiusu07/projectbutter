package com.butter.mixin.entities;

import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** What a renderer tells the game's own frustum test. */
@Mixin(EntityRenderer.class)
public interface EntityRendererCullAccessor {
	@Invoker("getBoundingBoxForCulling")
	AABB butter$boundingBoxForCulling(Entity entity, float partialTick);

	@Invoker("affectedByCulling")
	boolean butter$affectedByCulling(Entity entity);
}
