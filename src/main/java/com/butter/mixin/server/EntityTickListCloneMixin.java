package com.butter.mixin.server;

import com.butter.opt.server.ServerTweaks;
import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTickList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * When an entity is added or removed while the level is ticking its entities (a mob spawns, an
 * arrow is shot), vanilla copies the whole entity map entry by entry, hashing each id again. As
 * Lithium's {@code collections.entity_ticking}, Butter clones the map instead (an array copy) and
 * keeps the old one for the loop that is still running. Same entities, same order.
 */
@Mixin(EntityTickList.class)
public class EntityTickListCloneMixin {
	@Shadow
	private Int2ObjectMap<Entity> active;

	@Shadow
	private Int2ObjectMap<Entity> passive;

	@Inject(method = "ensureActiveIsNotIterated",
		at = @At(value = "INVOKE", target = "Lit/unimi/dsi/fastutil/ints/Int2ObjectMap;clear()V"), cancellable = true)
	private void butter$clone(CallbackInfo ci) {
		if (ServerTweaks.cloneTickList() && this.active instanceof Int2ObjectLinkedOpenHashMap<Entity> current) {
			this.passive = current;
			this.active = current.clone();
			ServerTweaks.tickListCloned();
			ci.cancel();
		}
	}
}
