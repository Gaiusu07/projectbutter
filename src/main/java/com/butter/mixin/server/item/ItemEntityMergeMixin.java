package com.butter.mixin.server.item;

import com.butter.opt.server.ItemMergeTweaks;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;
import java.util.function.Predicate;

/** Merge search keeps only neighbours holding the same item ({@link ItemMergeTweaks}). */
@Mixin(ItemEntity.class)
public abstract class ItemEntityMergeMixin {
	@WrapOperation(method = "mergeWithNeighbours", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/Level;getEntitiesOfClass(Ljava/lang/Class;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;"))
	private List<ItemEntity> butter$sameItemOnly(Level level, Class<ItemEntity> type, AABB box, Predicate<? super ItemEntity> filter,
		Operation<List<ItemEntity>> original) {
		if (!ItemMergeTweaks.isEnabled()) {
			return original.call(level, type, box, filter);
		}
		ItemMergeTweaks.search();
		Item item = ((ItemEntity) (Object) this).getItem().getItem();
		Predicate<ItemEntity> sameItem = other -> {
			if (other.getItem().getItem() != item) {
				ItemMergeTweaks.skipped();
				return false;
			}
			return filter.test(other);
		};
		return original.call(level, type, box, sameItem);
	}
}
