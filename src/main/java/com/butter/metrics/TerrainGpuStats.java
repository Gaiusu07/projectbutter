package com.butter.metrics;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * What Butter's terrain path actually sends to the GPU, counted where it happens: indirect draw
 * commands and the multi-draw calls that carry them, quads kept and skipped by direction culling
 * in every drawn frame, bytes uploaded through staging, and defragmentation moves.
 */
public final class TerrainGpuStats {
	private static final TerrainGpuStats INSTANCE = new TerrainGpuStats();

	/** Frames in which Butter drew terrain. */
	public final AtomicLong dispatchFrames = new AtomicLong();
	/** {@code drawIndexedIndirect} calls (one per region, layer and index type). */
	public final AtomicLong multiDrawCalls = new AtomicLong();
	/** Indirect commands inside those calls. */
	public final AtomicLong indirectCommands = new AtomicLong();
	/** Section-layers drawn: what vanilla's terrain path would submit as one command each, whole. */
	public final AtomicLong sectionLayers = new AtomicLong();
	public final AtomicLong quadsDrawn = new AtomicLong();
	public final AtomicLong quadsSkippedByFacing = new AtomicLong();
	/** Vertex and index data of compiled sections written through the staging ring. */
	public final AtomicLong meshUploadBytes = new AtomicLong();
	/** Per-frame section info and indirect commands written through the staging ring. */
	public final AtomicLong frameUploadBytes = new AtomicLong();
	/** Frames whose draw commands were reused as they were (nothing to rebuild). */
	public final AtomicLong commandReuseFrames = new AtomicLong();
	public final AtomicLong defragMoves = new AtomicLong();
	public final AtomicLong defragBytes = new AtomicLong();

	private TerrainGpuStats() {
	}

	public static TerrainGpuStats getInstance() {
		return INSTANCE;
	}

	public Snapshot snapshot() {
		return new Snapshot(dispatchFrames.get(), multiDrawCalls.get(), indirectCommands.get(), sectionLayers.get(),
			quadsDrawn.get(), quadsSkippedByFacing.get(), meshUploadBytes.get(), frameUploadBytes.get(),
			commandReuseFrames.get(), defragMoves.get(), defragBytes.get());
	}

	public record Snapshot(long dispatchFrames, long multiDrawCalls, long indirectCommands, long sectionLayers,
			long quadsDrawn, long quadsSkippedByFacing, long meshUploadBytes, long frameUploadBytes,
			long commandReuseFrames, long defragMoves, long defragBytes) {

		public Snapshot minus(Snapshot o) {
			return new Snapshot(dispatchFrames - o.dispatchFrames, multiDrawCalls - o.multiDrawCalls,
				indirectCommands - o.indirectCommands, sectionLayers - o.sectionLayers, quadsDrawn - o.quadsDrawn,
				quadsSkippedByFacing - o.quadsSkippedByFacing, meshUploadBytes - o.meshUploadBytes,
				frameUploadBytes - o.frameUploadBytes, commandReuseFrames - o.commandReuseFrames,
				defragMoves - o.defragMoves, defragBytes - o.defragBytes);
		}

		/**
		 * Bench lines, per drawn frame.
		 *
		 * @param vertexBytes bytes per terrain vertex, to turn skipped quads into vertex data not read
		 * @param frames      frames in the run, for the staging per-frame average
		 */
		public String toText(int vertexBytes, long frames) {
			if (dispatchFrames <= 0) {
				return "GPU do terreno -> Butter não desenhou o terreno neste bench (vanilla ou outro mod estava no controle).\n";
			}
			double f = dispatchFrames;
			long quads = quadsDrawn + quadsSkippedByFacing;
			double skippedPct = quads > 0 ? 100.0 * quadsSkippedByFacing / quads : 0.0;
			double skippedVertsPerFrame = quadsSkippedByFacing * 4.0 / f;
			StringBuilder sb = new StringBuilder();
			sb.append(String.format(Locale.ROOT,
				"GPU do terreno (por frame desenhado, %d frames) -> multi-draws: %.1f | comandos indiretos: %.0f | seções-camada: %.0f (o vanilla enviaria %.0f comandos inteiros)%n",
				dispatchFrames, multiDrawCalls / f, indirectCommands / f, sectionLayers / f, sectionLayers / f));
			sb.append(String.format(Locale.ROOT,
				"  Culling por direção na submissão: %.0f quads desenhados, %.0f pulados (%.1f%%) = %.0f vértices / %.2f MB de vértices a menos por frame%n",
				quadsDrawn / f, quadsSkippedByFacing / f, skippedPct, skippedVertsPerFrame, skippedVertsPerFrame * vertexBytes / (1024.0 * 1024.0)));
			double fr = Math.max(1, frames);
			sb.append(String.format(Locale.ROOT,
				"  Staging: malhas %.1f KB/frame (%.1f MB no total) | info+comandos %.1f KB/frame | comandos reaproveitados em %.0f%% dos frames | desfragmentação: %d movimentos (%.1f MB copiados na GPU)%n",
				meshUploadBytes / 1024.0 / fr, meshUploadBytes / (1024.0 * 1024.0), frameUploadBytes / 1024.0 / fr,
				100.0 * commandReuseFrames / f, defragMoves, defragBytes / (1024.0 * 1024.0)));
			return sb.toString();
		}
	}
}
