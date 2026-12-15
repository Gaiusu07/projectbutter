package com.butter.mixin.leak;

import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Camera.class)
public interface CameraLeakAccessor {
	@Accessor("level")
	void butter$setLevel(Level level);

	@Accessor("entity")
	void butter$setEntity(Entity entity);
}
