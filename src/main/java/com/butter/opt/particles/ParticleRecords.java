package com.butter.opt.particles;

import net.minecraft.client.particle.SingleQuadParticle;

/** The particles gathered for a frame, readable as {@link ParticleBatches} records. */
public interface ParticleRecords {
	/** One layer's particles. */
	interface Layer {
		int butter$recordCount();

		/** Writes every particle as one {@link ParticleBatches#RECORD_BYTES} record. */
		void butter$writeRecords(long ptr);
	}

	/** Null when the layer has none. */
	Layer butter$records(SingleQuadParticle.Layer layer);
}
