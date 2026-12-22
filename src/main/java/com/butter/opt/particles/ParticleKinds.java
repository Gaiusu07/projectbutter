package com.butter.opt.particles;

import net.minecraft.client.Camera;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;

/** What is known of a particle from its class alone. */
public final class ParticleKinds {
	private static final ClassValue<Boolean> PLAIN = new ClassValue<>() {
		@Override
		protected Boolean computeValue(Class<?> type) {
			try {
				return type.getMethod("extract", QuadParticleRenderState.class, Camera.class, float.class)
					.getDeclaringClass().getName().startsWith("net.minecraft.");
			} catch (NoSuchMethodException | LinkageError e) {
				return false;
			}
		}
	};

	private ParticleKinds() {
	}

	// Particles come in runs of the same kind; render thread only.
	private static Class<?> lastType;
	private static boolean lastAnswer;

	/** False for particles of other mods that draw their own way, which may be anywhere. Render thread. */
	public static boolean drawsAtItsPlace(Class<?> type) {
		if (type != lastType) {
			lastAnswer = PLAIN.get(type);
			lastType = type;
		}
		return lastAnswer;
	}
}
