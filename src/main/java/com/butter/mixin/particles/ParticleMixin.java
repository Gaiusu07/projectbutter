package com.butter.mixin.particles;

import com.butter.opt.particles.ParticleBlocks;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.core.BlockPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockAndLightGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;

/**
 * The two things particles spend most of their time on. Moving through open air skips the collision search. Light is
 * read from the world again only when the particle enters another block, or light or blocks changed; the game reads it
 * every frame. Particles that work out light their own way still do, on top of this.
 */
@Mixin(Particle.class)
public abstract class ParticleMixin {
	/** Read again after this many ticks no matter what, should a change go unnoticed. */
	@Unique
	private static final int BUTTER_LIGHT_TICKS = 10;

	@Shadow
	protected double x;
	@Shadow
	protected double y;
	@Shadow
	protected double z;
	@Shadow
	protected int age;

	@Unique
	private int butter$lightVersion;
	@Unique
	private int butter$lightAge;
	@Unique
	private int butter$lightX;
	@Unique
	private int butter$lightY;
	@Unique
	private int butter$lightZ;
	@Unique
	private int butter$light;

	@WrapOperation(method = "move", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/Entity;collideBoundingBox(Lnet/minecraft/world/phys/shapes/CollisionContext;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Lnet/minecraft/world/level/Level;Ljava/util/List;)Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 butter$skipEmptyAir(CollisionContext context, Vec3 move, AABB box, Level level, List<VoxelShape> others, Operation<Vec3> original) {
		if (others.isEmpty() && ParticleBlocks.isEnabled() && ParticleBlocks.isPathClear(level, box, move)) {
			return move;
		}
		return original.call(context, move, box, level, others);
	}

	@Unique
	private boolean butter$isLightKnown() {
		return this.butter$lightVersion == ParticleBlocks.lightVersion()
			&& this.age - this.butter$lightAge < BUTTER_LIGHT_TICKS && this.age >= this.butter$lightAge
			&& Mth.floor(this.x) == this.butter$lightX && Mth.floor(this.y) == this.butter$lightY && Mth.floor(this.z) == this.butter$lightZ
			&& ParticleBlocks.isEnabled();
	}

	@WrapOperation(method = "getLightCoords", at = @At(value = "INVOKE", target = "Lnet/minecraft/core/BlockPos;containing(DDD)Lnet/minecraft/core/BlockPos;"))
	private BlockPos butter$noPositionNeeded(double x, double y, double z, Operation<BlockPos> original) {
		return this.butter$isLightKnown() ? BlockPos.ZERO : original.call(x, y, z);
	}

	@WrapOperation(method = "getLightCoords", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;hasChunkAt(Lnet/minecraft/core/BlockPos;)Z"))
	private boolean butter$chunkIsThere(ClientLevel level, BlockPos pos, Operation<Boolean> original) {
		return pos == BlockPos.ZERO || original.call(level, pos);
	}

	@WrapOperation(method = "getLightCoords", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/util/LightCoordsUtil;getLightCoords(Lnet/minecraft/world/level/BlockAndLightGetter;Lnet/minecraft/core/BlockPos;)I"))
	private int butter$keepLight(BlockAndLightGetter level, BlockPos pos, Operation<Integer> original) {
		if (pos == BlockPos.ZERO) {
			return this.butter$light;
		}
		int light = original.call(level, pos);
		if (ParticleBlocks.isEnabled()) {
			this.butter$light = light;
			this.butter$lightX = pos.getX();
			this.butter$lightY = pos.getY();
			this.butter$lightZ = pos.getZ();
			this.butter$lightAge = this.age;
			this.butter$lightVersion = ParticleBlocks.lightVersion();
		}
		return light;
	}
}
