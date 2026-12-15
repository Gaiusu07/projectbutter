package com.butter.api.vulkan;

import com.mojang.renderpearl.api.commands.RenderPass;

/**
 * A terrain pass whose draw commands Butter has already built and uploaded. Valid for the frame it
 * was prepared in; draw it inside a render pass the caller opened.
 */
public interface PreparedTerrainPass {
	/** A pass with nothing to draw (no sections in view, or Butter not owning terrain). */
	PreparedTerrainPass EMPTY = new PreparedTerrainPass() {
		@Override
		public boolean draw(RenderPass renderPass) {
			return false;
		}

		@Override
		public int sectionCount() {
			return 0;
		}

		@Override
		public int drawCommandCount() {
			return 0;
		}
	};

	/**
	 * Records the pass into {@code renderPass}.
	 *
	 * @return {@code true} if anything was drawn
	 */
	boolean draw(RenderPass renderPass);

	/** Sections that passed culling for this pass. */
	int sectionCount();

	/** Indirect draw commands built for this pass. */
	int drawCommandCount();

	/** Quads skipped by the pass's face filter. */
	default long quadsCulledByFacing() {
		return 0L;
	}
}
