package com.butter.core;

import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.learning.WorldPatternLearner;
import com.butter.metrics.ButterMetrics;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.Locale;

/**
 * Registers client-side {@code /butter} commands ({@code ui}, {@code bench}, {@code reload}).
 */
public final class ButterCommands {
	private ButterCommands() {
	}

	public static void register() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
			dispatcher.register(ClientCommands.literal("butter")
				.then(ClientCommands.literal("ui")
					.executes(ctx -> {
						try {
							ButterClientMod.requestOpenConfigScreen();
							ctx.getSource().sendFeedback(
								Component.translatable("butter.cmd.ui.opening").withStyle(ChatFormatting.GOLD)
							);
							return 1;
						} catch (Throwable t) {
							ButterClientMod.LOGGER.warn("[Butter] Error executing /butter ui.", t);
							ctx.getSource().sendError(Component.literal("[Butter] Failed to open UI: " + t.getMessage()));
							return 0;
						}
					}))
				.then(ClientCommands.literal("bench")
					.executes(ctx -> {
						try {
							ButterMetrics metrics = ButterMetrics.getInstance();
							Minecraft client = ctx.getSource().getClient();
							boolean started = metrics.startBenchmark(report -> {
								if (client != null) {
									client.execute(() -> {
										if (client.player != null) {
											for (Component line : report.toChatLines()) {
												client.player.sendSystemMessage(line);
											}
										}
									});
								}
							});
							if (!started) {
								ctx.getSource().sendError(Component.translatable(
									"butter.cmd.bench.already_running",
									String.format(Locale.ROOT, "%.1f", metrics.getBenchmarkRemainingSeconds())
								));
								return 0;
							}
							ctx.getSource().sendFeedback(
								Component.translatable("butter.cmd.bench.started").withStyle(ChatFormatting.YELLOW)
							);
							return 1;
						} catch (Throwable t) {
							ButterClientMod.LOGGER.warn("[Butter] Error executing /butter bench.", t);
							ctx.getSource().sendError(Component.literal("[Butter] Benchmark error: " + t.getMessage()));
							return 0;
						}
					}))
				.then(ClientCommands.literal("apitest")
					.then(ClientCommands.literal("start").executes(ctx -> {
						for (String line : ButterApiSelfTest.start()) {
							ctx.getSource().sendFeedback(Component.literal("[Butter] " + line));
						}
						return 1;
					}))
					.then(ClientCommands.literal("report").executes(ctx -> {
						try {
							for (String line : ButterApiSelfTest.report()) {
								ctx.getSource().sendFeedback(Component.literal("[Butter] " + line));
							}
							return 1;
						} catch (Throwable t) {
							ButterClientMod.LOGGER.warn("[Butter] apitest report failed.", t);
							ctx.getSource().sendError(Component.literal("[Butter] apitest error: " + t));
							return 0;
						}
					})))
				.then(ClientCommands.literal("reload")
					.executes(ctx -> {
						try {
							ButterConfig reloaded = ButterConfigManager.reload();
							ctx.getSource().sendFeedback(
								Component.translatable("butter.cmd.reload.done", reloaded.general.profile.getDisplayNameComponent())
									.withStyle(ChatFormatting.GREEN)
							);
							return 1;
						} catch (Throwable t) {
							ButterClientMod.LOGGER.warn("[Butter] Error executing /butter reload.", t);
							ctx.getSource().sendError(Component.literal("[Butter] Reload error: " + t.getMessage()));
							return 0;
						}
					}))
				.then(ClientCommands.literal("learn")
					.then(ClientCommands.literal("status")
						.executes(ctx -> {
							try {
								for (Component line : WorldPatternLearner.getInstance().buildStatusChatLines()) {
									ctx.getSource().sendFeedback(line);
								}
								return 1;
							} catch (Throwable t) {
								ButterClientMod.LOGGER.warn("[Butter] Error executing /butter learn status.", t);
								ctx.getSource().sendError(Component.literal("[Butter] Learn status error: " + t.getMessage()));
								return 0;
							}
						}))
					.then(ClientCommands.literal("reset")
						.executes(ctx -> {
							try {
								WorldPatternLearner.getInstance().resetCurrentWorldMemory();
								ctx.getSource().sendFeedback(
									Component.translatable("butter.cmd.learn.reset").withStyle(ChatFormatting.YELLOW)
								);
								return 1;
							} catch (Throwable t) {
								ButterClientMod.LOGGER.warn("[Butter] Error executing /butter learn reset.", t);
								ctx.getSource().sendError(Component.literal("[Butter] Learn reset error: " + t.getMessage()));
								return 0;
							}
						})))
				.then(ClientCommands.literal("autotune")
					.executes(ctx -> startAutoTune(ctx.getSource()))
					.then(ClientCommands.literal("stop")
						.executes(ctx -> {
							boolean stopping = com.butter.tuning.ButterAutoTuner.getInstance().stop();
							ctx.getSource().sendFeedback(Component.translatable(
								stopping ? "butter.cmd.autotune.stopping" : "butter.cmd.autotune.not_running").withStyle(ChatFormatting.YELLOW));
							return stopping ? 1 : 0;
						}))
					.then(ClientCommands.literal("undo")
						.executes(ctx -> {
							com.butter.tuning.ButterAutoTuner tuner = com.butter.tuning.ButterAutoTuner.getInstance();
							if (tuner.isRunning()) {
								ctx.getSource().sendError(Component.translatable("butter.cmd.autotune.running"));
								return 0;
							}
							boolean undone = tuner.undo();
							ctx.getSource().sendFeedback(Component.translatable(
								undone ? "butter.cmd.autotune.undone" : "butter.cmd.autotune.no_undo").withStyle(ChatFormatting.YELLOW));
							return undone ? 1 : 0;
						})))
				.then(ClientCommands.literal("lowoverhead")
					.then(ClientCommands.literal("on")
						.executes(ctx -> setLowOverheadMode(ctx.getSource(), true)))
					.then(ClientCommands.literal("off")
						.executes(ctx -> setLowOverheadMode(ctx.getSource(), false))))
			)
		);
	}

	private static int setLowOverheadMode(
		net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource source,
		boolean enabled
	) {
		try {
			ButterConfigManager.get().general.lowOverheadMode = enabled;
			ButterConfigManager.save();
			source.sendFeedback(Component.translatable(
				enabled ? "butter.cmd.lowoverhead.enabled" : "butter.cmd.lowoverhead.disabled"
			).withStyle(enabled ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
			return 1;
		} catch (Throwable t) {
			ButterClientMod.LOGGER.warn("[Butter] Error executing /butter lowoverhead.", t);
			source.sendError(Component.literal("[Butter] Low overhead mode error: " + t.getMessage()));
			return 0;
		}
	}

	private static int startAutoTune(net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource source) {
		Minecraft mc = source.getClient();
		if (mc == null || mc.level == null || mc.player == null) {
			source.sendError(Component.translatable("butter.cmd.autotune.no_world"));
			return 0;
		}
		if (ButterMetrics.getInstance().isBenchmarkRunning() || !com.butter.tuning.ButterAutoTuner.getInstance().start()) {
			source.sendError(Component.translatable("butter.cmd.autotune.running"));
			return 0;
		}
		return 1;
	}
}
