package com.butter.test;

import com.butter.config.ButterConfigManager;
import com.butter.opt.pacing.FramePacingBudget;
import com.butter.opt.chunk.SectionCopyPool;
import com.sun.management.ThreadMXBean;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;

/**
 * Fails when Butter starts creating noticeably more garbage again, in a scene that is always the
 * same: a flat world with a lake and some blocks. Garbage is what the collector's pauses come from,
 * and it creeps back in without anything looking wrong.
 *
 * <p>Run with {@code gradlew runClientGameTest}. The limits are about one and a half times what was
 * measured when they were set; raise one only for something that is worth its garbage.
 */
public class GarbageTest implements FabricClientGameTest {
	private static final double MAX_MB_PER_REBUILD = 18;
	private static final double MAX_KB_PER_FRAME_STANDING = 120;
	private static final double MAX_KB_PER_SINGLE_BUILD = 80;
	private static final double MAX_COPIES_PER_SINGLE_BUILD = 3;
	private static final int ROUNDS = 9;
	private static final int SINGLE_BUILDS = 256;

	private final ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();

	@Override
	public void runTest(ClientGameTestContext context) {
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			context.runOnClient(mc -> {
				mc.options.renderDistance().set(10);
				// Every section is really built, every time.
				ButterConfigManager.get().vulkanChunk.meshCache = false;
				ButterConfigManager.get().vulkanChunk.reuseBlockCopies = !Boolean.getBoolean("butter.test.noReuse");
			});
			for (String command : new String[] {
				"gamemode creative @a",
				"fill -40 -61 -40 40 -61 40 water",
				"fill -40 -62 -40 40 -62 40 water",
				"fill 41 -60 -40 48 -50 40 stone",
				"fill -48 -60 -40 -41 -55 40 glass",
				"time set noon"
			}) {
				world.getServer().runCommand(command);
			}
			context.waitTicks(200);

			Reading still = read(context);
			context.waitTicks(100);
			Reading stillEnd = read(context);
			double perFrame = (double) (stillEnd.render - still.render) / (stillEnd.frames - still.frames);

			double[] rebuilds = new double[ROUNDS];
			for (int i = 0; i < ROUNDS; i++) {
				Reading before = read(context);
				context.runOnClient(mc -> mc.levelExtractor.allChanged());
				context.waitTicks(30);
				Reading after = read(context);
				rebuilds[i] = (after.workers - before.workers + after.render - before.render - perFrame * (after.frames - before.frames)) / 1e6;
			}

			// One by one, as while flying: each build needs the sections around it, which did not change.
			Reading before = read(context);
			long copiesBefore = SectionCopyPool.copiesMade();
			for (int i = 0; i < SINGLE_BUILDS; i++) {
				int cx = i % 8 - 4;
				int cz = i / 8 % 8 - 4;
				context.runOnClient(mc -> mc.levelExtractor.setSectionDirty(cx, -4, cz));
				context.waitTick();
			}
			Reading after = read(context);
			double single = (after.workers - before.workers + after.render - before.render - perFrame * (after.frames - before.frames)) / SINGLE_BUILDS / 1e3;

			double copies = (double) (SectionCopyPool.copiesMade() - copiesBefore) / SINGLE_BUILDS;

			Arrays.sort(rebuilds);
			double rebuild = rebuilds[ROUNDS / 2]; // the first ones still run in the interpreter
			double standing = perFrame / 1e3;
			String result = String.format(Locale.ROOT, "[Butter test] garbage: %.1f MB per full rebuild (limit %.0f), %.0f KB and %.1f block copies per section built alone (limits %.0f and %.0f), %.1f KB per frame standing still (limit %.0f)",
				rebuild, MAX_MB_PER_REBUILD, single, copies, MAX_KB_PER_SINGLE_BUILD, MAX_COPIES_PER_SINGLE_BUILD, standing, MAX_KB_PER_FRAME_STANDING);
			System.out.println(result);
			if (rebuild > MAX_MB_PER_REBUILD || single > MAX_KB_PER_SINGLE_BUILD || copies > MAX_COPIES_PER_SINGLE_BUILD || standing > MAX_KB_PER_FRAME_STANDING) {
				throw new AssertionError(result);
			}
		}
	}

	/** Bytes created so far by the threads that draw and build, and frames drawn. */
	private record Reading(long render, long workers, long frames) {
	}

	private Reading read(ClientGameTestContext context) {
		long workers = 0L;
		for (Thread thread : Thread.getAllStackTraces().keySet()) {
			if (thread.getName().startsWith("Worker-Main")) {
				workers += Math.max(0L, threads.getThreadAllocatedBytes(thread.threadId()));
			}
		}
		long total = workers;
		return context.computeOnClient(mc -> new Reading(threads.getThreadAllocatedBytes(Thread.currentThread().threadId()), total,
			FramePacingBudget.getInstance().getFrameNumber()));
	}
}
