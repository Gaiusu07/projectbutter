package com.butter.opt.render.vulkan;

import com.butter.config.ButterConfigManager;
import net.fabricmc.loader.api.FabricLoader;

import java.util.Locale;

/**
 * Skips Vulkan commands that would set state the command buffer already has.
 *
 * <p>In vanilla 26.3, every {@code RenderPass.setPipeline} rebinds the pipeline, empties the
 * backend's uniform list and makes the frontend set every uniform again, so the next draw pushes the
 * whole descriptor set even when nothing changed. Vertex and index buffers are rebound on every call
 * too. In one render pass, Butter keeps what is bound and drops:
 * <ul>
 *   <li>a {@code setPipeline} with the pipeline that is already bound, which also keeps the pushed
 *       descriptors valid;</li>
 *   <li>a {@code setUniform} whose value equals the one already set, so it does not mark the
 *       descriptors dirty;</li>
 *   <li>a vertex or index buffer bind with the same buffer, offset and type as the last one.</li>
 * </ul>
 * The idea follows Polydium's bind and descriptor skips, so this stays off while Polydium is
 * installed. Counters are touched only on the render thread.
 */
public final class VulkanStateSkip {
	private static final boolean POLYDIUM = FabricLoader.getInstance().isModLoaded("polydium");

	private static long pipelineCalls;
	private static long pipelineSkips;
	private static long uniformCalls;
	private static long uniformSkips;
	private static long bufferCalls;
	private static long bufferSkips;

	private VulkanStateSkip() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.pacing.skipRedundantVulkanState && !POLYDIUM;
	}

	public static void pipeline(boolean skipped) {
		pipelineCalls++;
		if (skipped) {
			pipelineSkips++;
		}
	}

	public static void uniform(boolean skipped) {
		uniformCalls++;
		if (skipped) {
			uniformSkips++;
		}
	}

	public static void buffer(boolean skipped) {
		bufferCalls++;
		if (skipped) {
			bufferSkips++;
		}
	}

	public static long[] beginBench() {
		return new long[]{pipelineCalls, pipelineSkips, uniformCalls, uniformSkips, bufferCalls, bufferSkips};
	}

	public static String statsText(long[] start) {
		if (POLYDIUM) {
			return "Estado Vulkan repetido -> feito pelo Polydium" + System.lineSeparator();
		}
		if (!isEnabled()) {
			return "Estado Vulkan repetido -> desligado" + System.lineSeparator();
		}
		long pc = pipelineCalls - start[0];
		long ps = pipelineSkips - start[1];
		long uc = uniformCalls - start[2];
		long us = uniformSkips - start[3];
		long bc = bufferCalls - start[4];
		long bs = bufferSkips - start[5];
		return String.format(Locale.ROOT,
			"Estado Vulkan repetido -> pipelines %d de %d pulados (%.0f%%), uniforms %d de %d (%.0f%%), buffers %d de %d (%.0f%%)%n",
			ps, pc, pct(ps, pc), us, uc, pct(us, uc), bs, bc, pct(bs, bc));
	}

	private static double pct(long part, long total) {
		return total == 0 ? 0.0 : part * 100.0 / total;
	}
}
