package com.butter.mixin.server.collision;

import com.butter.opt.server.SolidEntityIndex;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.EntityGetter;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.List;
import java.util.function.Predicate;

/**
 * Collision queries look only at the solid entities of the nearby sections ({@link SolidEntityIndex}).
 * A redirect, as Lithium uses at this spot; the plugin leaves it out when Lithium is installed.
 */
@Mixin(EntityGetter.class)
public interface EntityGetterSolidMixin {
	@Redirect(method = "getEntityCollisions(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Ljava/util/List;",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/EntityGetter;getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;"))
	private List<Entity> butter$solidOnly(EntityGetter getter, Entity except, AABB box, Predicate<? super Entity> predicate) {
		List<Entity> fast = SolidEntityIndex.collisionCandidates(getter, except, box, predicate);
		return fast != null ? fast : getter.getEntities(except, box, predicate);
	}
}
