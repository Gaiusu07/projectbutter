package com.butter.mixin.server.explosion;

import com.butter.opt.server.ExplosionTweaks;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Explosion block rays that read each block once per explosion ({@link ExplosionTweaks}). */
@Mixin(ServerExplosion.class)
public abstract class ServerExplosionRayMixin {
	@Shadow
	@Final
	private ServerLevel level;

	@Shadow
	@Final
	private Vec3 center;

	@Shadow
	@Final
	private float radius;

	@Shadow
	@Final
	private ExplosionDamageCalculator damageCalculator;

	@Inject(method = "calculateExplodedPositions", at = @At("HEAD"), cancellable = true)
	private void butter$cachedRays(CallbackInfoReturnable<List<BlockPos>> cir) {
		if (!ExplosionTweaks.isEnabled()) {
			return;
		}
		ServerExplosion explosion = (ServerExplosion) (Object) this;
		ServerLevel level = this.level;
		ExplosionDamageCalculator calculator = this.damageCalculator;
		net.minecraft.util.RandomSource random = level.getRandom();
		Set<BlockPos> exploded = new HashSet<>();
		ExplosionTweaks.Cache cache = ExplosionTweaks.open();
		long stepCount = 0;
		long readCount = 0;
		try {
			for (int i = 0; i < 16; i++) {
				for (int j = 0; j < 16; j++) {
					for (int k = 0; k < 16; k++) {
						if (i != 0 && i != 15 && j != 0 && j != 15 && k != 0 && k != 15) {
							continue;
						}
						double dx = (double) ((float) i / 15.0F * 2.0F - 1.0F);
						double dy = (double) ((float) j / 15.0F * 2.0F - 1.0F);
						double dz = (double) ((float) k / 15.0F * 2.0F - 1.0F);
						double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
						dx /= length;
						dy /= length;
						dz /= length;
						float power = this.radius * (0.7F + random.nextFloat() * 0.6F);
						double x = this.center.x;
						double y = this.center.y;
						double z = this.center.z;
						while (power > 0.0F) {
							stepCount++;
							int bx = Mth.floor(x);
							int by = Mth.floor(y);
							int bz = Mth.floor(z);
							long key = BlockPos.asLong(bx, by, bz);
							int slot = cache.find(key);
							if (slot < 0) {
								slot = -1 - slot;
								readCount++;
								BlockPos pos = new BlockPos(bx, by, bz);
								BlockState state = level.getBlockState(pos);
								FluidState fluid = level.getFluidState(pos);
								byte flags = 0;
								float resistance = 0.0F;
								if (level.isInWorldBounds(pos)) {
									flags = 1;
									Optional<Float> value = calculator.getBlockExplosionResistance(explosion, level, pos, state, fluid);
									if (value.isPresent()) {
										flags |= 2;
										resistance = value.get();
									}
								}
								cache.fill(slot, key);
								cache.positions[slot] = pos;
								cache.states[slot] = state;
								cache.resistances[slot] = resistance;
								cache.flags[slot] = flags;
							}
							byte flags = cache.flags[slot];
							if ((flags & 1) == 0) {
								break;
							}
							if ((flags & 2) != 0) {
								power -= (cache.resistances[slot] + 0.3F) * 0.3F;
							}
							BlockPos pos = cache.positions[slot];
							if (power > 0.0F && calculator.shouldBlockExplode(explosion, level, pos, cache.states[slot], power)) {
								exploded.add(pos);
							}
							x += dx * 0.30000001192092896;
							y += dy * 0.30000001192092896;
							z += dz * 0.30000001192092896;
							power -= 0.22500001F;
						}
					}
				}
			}
		} finally {
			java.util.Arrays.fill(cache.positions, null);
			java.util.Arrays.fill(cache.states, null);
			ExplosionTweaks.close(cache, stepCount, readCount);
		}
		cir.setReturnValue(new ObjectArrayList<>(exploded));
	}
}
