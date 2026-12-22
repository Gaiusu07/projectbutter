package com.butter.opt.visibility.gpu;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.mixin.visibility.VulkanCommandEncoderAccessor;
import com.butter.opt.chunk.region.TerrainRenderRegionManager;
import com.butter.opt.visibility.occlusion.GpuLimitMonitor;
import com.butter.opt.visibility.occlusion.HiZOcclusion;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.mojang.renderpearl.frontend.FrontendCommandEncoder;
import net.minecraft.util.Util;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRPushDescriptor;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.CompletableFuture;

/**
 * Two-pass occlusion culling of terrain on the GPU.
 *
 * <ol>
 *   <li>Before the main pass, a compute step leaves an instance only in the opaque draw commands of sections that
 *   were visible last frame, and the main pass draws them.</li>
 *   <li>Right after them the pass is closed, their depth is reduced to a small pyramid, and every section in the
 *   frame has its geometry's box tested against it. The commands are rewritten: opaque ones for the visible
 *   sections the first pass left out, translucent ones for everything visible. The pass resumes and draws them.</li>
 * </ol>
 *
 * <p>The depth and the test both belong to the frame being drawn, so nothing is hidden by old data: last frame's
 * answer only decides which of the two passes draws a section. That is what lets it work while the camera moves,
 * unlike {@link HiZOcclusion}, which stays as the path for when this one is off or cannot run.
 *
 * <p>Commands keep their place and only have their instance count set to 0 or 1, so drawing needs neither an
 * indirect count nor anything read back by the CPU. Depth is reversed-Z (near = 1, far = 0).
 */
public final class GpuOcclusionCuller {
	/** Not a usage of the game's: {@code VulkanConstStorageUsageMixin} turns it into a storage buffer. */
	public static final int USAGE_STORAGE = 1 << 24;
	private static final int SECTIONS_PER_REGION = 256;
	private static final int INITIAL_REGION_SLOTS = 1024;
	private static final int GROUP = 64;
	private static final int STATS_BYTES = 16;
	private static final int STATS_SLOTS = 4;
	private static final int STATS_INTERVAL = 8;

	private static final GpuOcclusionCuller INSTANCE = new GpuOcclusionCuller();

	public static GpuOcclusionCuller getInstance() {
		return INSTANCE;
	}

	private boolean tripped;
	private Boolean supported;
	private CompletableFuture<GpuCullPipelines> compiling;
	private GpuCullPipelines pipelines;

	private GpuBuffer history;
	private int historySlots;
	private boolean historyFresh;
	private GpuBuffer states;
	private GpuBuffer pyramid;
	private GpuBuffer stats;
	private final GpuBuffer[] statsRead = new GpuBuffer[STATS_SLOTS];
	private final boolean[] statsPending = new boolean[STATS_SLOTS];

	// This frame (render thread).
	private final Matrix4f viewProj = new Matrix4f();
	private double camX;
	private double camY;
	private double camZ;
	private long frame;
	private boolean active;
	/** The first pass's commands went out and the second step has not run yet. */
	private boolean betweenPending;
	private GpuBuffer commands;
	private GpuBuffer infos;
	private GpuBuffer sections;
	private int opaqueCommands;
	private int totalCommands;
	private int sectionCount;
	private RenderTarget mainTarget;
	private RenderPass resumedPass;

	/** Automatic mode: whether it is worth it here. */
	private final CullPayoff payoff = new CullPayoff();

	/** The camera the commands' current visibility was worked out for. */
	private final Matrix4f testedViewProj = new Matrix4f();
	private double testedX;
	private double testedY;
	private double testedZ;
	private GpuBuffer testedCommands;

	// Stats, sampled every few frames.
	private long culledFrames;
	private long sampledFrames;
	private long tested;
	private long hidden;
	private long late;
	private long wasted;

	private GpuOcclusionCuller() {
		ButterConfigManager.addListener(ignored -> tripped = false);
	}

	/** Extra usage for the buffers the compute steps read or write; 0 where there is no compute. */
	public int storageUsage() {
		return isSupported() ? USAGE_STORAGE : 0;
	}

	private boolean isSupported() {
		if (supported == null) {
			GpuDevice device = RenderSystem.tryGetDevice();
			if (device == null) {
				return false;
			}
			supported = encoder(device) != null;
		}
		return supported;
	}

	private static VulkanCommandEncoder encoder(GpuDevice device) {
		return device.createCommandEncoder() instanceof FrontendCommandEncoder front
			&& front.backend() instanceof VulkanCommandEncoder vulkan ? vulkan : null;
	}

	/** Whether the CPU path must stay out: this one is in use, or idle for reasons that hold for both. */
	public boolean replacesCpuPath() {
		return isAvailable() && !payoff.ruledOut();
	}

	private boolean isAvailable() {
		ButterConfig config = ButterConfigManager.get();
		return !tripped && config.general.modEnabled && config.visibility.hiZOcclusionCulling && config.visibility.gpuOcclusionCulling
			&& !ButterVulkanApi.isShaderBackendActive() && isSupported();
	}

	/** Once per frame: on, and in automatic mode with the GPU as the limit and a gain that was measured. */
	private boolean wantsCulling() {
		if (!isAvailable()) {
			payoff.idle();
			return false;
		}
		if (!ButterConfigManager.get().visibility.hiZOnlyWhenGpuLimited) {
			payoff.idle();
			return true;
		}
		if (!GpuLimitMonitor.getInstance().isGpuLimited() || !pipelinesReady()) {
			payoff.idle();
			return false;
		}
		return payoff.nextFrame();
	}

	/**
	 * Called by the region path before it builds this frame's commands.
	 *
	 * @return whether the commands of this frame must be prepared for culling
	 */
	public boolean beginFrame(Matrix4fc modelView, double x, double y, double z) {
		frame++;
		active = false;
		betweenPending = false;
		if (modelView == null || !wantsCulling() || !HiZOcclusion.getInstance().viewProjection(modelView, viewProj) || !pipelinesReady()) {
			testedCommands = null;
			return false;
		}
		camX = x;
		camY = y;
		camZ = z;
		active = true;
		return true;
	}

	private boolean pipelinesReady() {
		if (pipelines != null) {
			return true;
		}
		if (compiling == null) {
			VkDevice device = ((VulkanCommandEncoderAccessor) encoder(RenderSystem.getDevice())).butter$device().vkDevice();
			compiling = CompletableFuture.supplyAsync(() -> {
				try {
					return new GpuCullPipelines(device);
				} catch (Exception e) {
					throw new IllegalStateException(e);
				}
			}, Util.backgroundExecutor());
		}
		if (!compiling.isDone()) {
			return false;
		}
		try {
			pipelines = compiling.join();
			return true;
		} catch (Throwable t) {
			trip("compiling its shaders", t);
			return false;
		} finally {
			compiling = null;
		}
	}

	/**
	 * Outside any render pass, with the frame's commands uploaded: sets up the first pass.
	 *
	 * @param reused the commands are last frame's, with nothing drawn by them changed since
	 */
	public void recordFirstPass(GpuBuffer commandBuffer, GpuBuffer infoBuffer, GpuBuffer sectionBuffer,
			int opaque, int total, int sectionTotal, int regionSlots, boolean reused) {
		if (!active || commandBuffer == null || total <= 0) {
			return;
		}
		commands = commandBuffer;
		infos = infoBuffer;
		sections = sectionBuffer;
		opaqueCommands = opaque;
		totalCommands = total;
		sectionCount = sectionTotal;
		GpuDevice device = RenderSystem.getDevice();
		ensureBuffers(device, sectionTotal, regionSlots);
		VulkanCommandEncoder encoder = encoder(device);
		VkCommandBuffer cb = encoder.allocateAndBeginTransientCommandBuffer();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			if (historyFresh) {
				historyFresh = false;
				VK10.vkCmdFillBuffer(cb, vk(history), 0L, VK10.VK_WHOLE_SIZE, 0);
			}
			VK10.vkCmdFillBuffer(cb, vk(stats), 0L, VK10.VK_WHOLE_SIZE, 0);
			VulkanCommandEncoder.memoryBarrier(cb, stack);
			if (opaque > 0) {
				bind(cb, stack, pipelines.first, null, commands, sections, history);
				ByteBuffer push = stack.malloc(4).putInt(0, opaque);
				VK10.vkCmdPushConstants(cb, pipelines.first.layout, VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
				VK10.vkCmdDispatch(cb, groups(opaque), 1, 1);
			}
			barrierToDraws(cb, stack);
		}
		finish(encoder, cb);
		culledFrames++;
		// Same camera, same terrain: last frame's answer is this one's, and the first pass draws all of it.
		betweenPending = !(reused && testedCommands == commandBuffer && viewProj.equals(testedViewProj)
			&& camX == testedX && camY == testedY && camZ == testedZ);
		if (betweenPending) {
			testedCommands = null;
		}
	}

	public void beginMainPass(RenderTarget target, RenderPass pass) {
		mainTarget = target;
		payoff.begin(pass);
		resumedPass = null;
	}

	/** The pass the rest of the main pass must use, when this replaced it; null otherwise. */
	public RenderPass endMainPass() {
		RenderPass resumed = resumedPass;
		mainTarget = null;
		resumedPass = null;
		return resumed;
	}

	/**
	 * Right after the opaque terrain of the first pass: runs the test and draws what it found missing.
	 *
	 * @return the pass to go on with
	 */
	public RenderPass runSecondPass(RenderPass pass) {
		testAndDrawMissing(pass);
		RenderPass live = resumedPass != null ? resumedPass : pass;
		payoff.end(live);
		return live;
	}

	private void testAndDrawMissing(RenderPass pass) {
		if (!betweenPending || pass == null || mainTarget == null) {
			return;
		}
		GpuTextureView depthView = mainTarget.getDepthTextureView();
		GpuTextureView colorView = mainTarget.getColorTextureView();
		if (!(depthView instanceof VulkanGpuTextureView depth) || colorView == null
			|| !(RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST) instanceof VulkanGpuSampler sampler)) {
			trip("reading the depth buffer", null);
			return;
		}
		betweenPending = false;
		pass.close();
		GpuDevice device = RenderSystem.getDevice();
		try {
			recordTest(encoder(device), depth, sampler);
			testedCommands = commands;
			testedViewProj.set(viewProj);
			testedX = camX;
			testedY = camY;
			testedZ = camZ;
		} catch (Throwable t) {
			trip("the visibility test", t);
		}
		// Always resume: the rest of the frame draws into the main targets, depth kept.
		RenderPass resumed = device.createCommandEncoder().createRenderPass(
			() -> "Main pass (resumed after Butter's visibility test)", colorView, Optional.empty(), depthView, OptionalDouble.empty());
		RenderSystem.bindDefaultUniforms(resumed);
		resumedPass = resumed;
		if (!tripped) {
			TerrainRenderRegionManager.getInstance().renderOpaqueAgain(resumed);
		}
	}

	private void recordTest(VulkanCommandEncoder encoder, VulkanGpuTextureView depth, VulkanGpuSampler sampler) {
		VkCommandBuffer cb = encoder.allocateAndBeginTransientCommandBuffer();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VulkanCommandEncoder.memoryBarrier(cb, stack);
			VkDescriptorImageInfo.Buffer image = VkDescriptorImageInfo.calloc(1, stack)
				.sampler(sampler.vkSampler()).imageView(depth.vkImageView()).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
			bind(cb, stack, pipelines.depth, image, pyramid);
			VK10.vkCmdDispatch(cb, GpuCullPipelines.WIDTH / 16, GpuCullPipelines.HEIGHT / 16, 1);
			barrierToCompute(cb, stack);

			bind(cb, stack, pipelines.test, null, infos, sections, history, states, pyramid, stats);
			int blockX = (int) Math.floor(camX);
			int blockY = (int) Math.floor(camY);
			int blockZ = (int) Math.floor(camZ);
			ByteBuffer push = stack.malloc(96);
			viewProj.get(0, push);
			push.putInt(64, blockX).putInt(68, blockY).putInt(72, blockZ).putInt(76, sectionCount);
			push.putFloat(80, (float) (camX - blockX)).putFloat(84, (float) (camY - blockY)).putFloat(88, (float) (camZ - blockZ)).putFloat(92, 0f);
			VK10.vkCmdPushConstants(cb, pipelines.test.layout, VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
			VK10.vkCmdDispatch(cb, groups(sectionCount), 1, 1);
			barrierToCompute(cb, stack);

			bind(cb, stack, pipelines.second, null, commands, states);
			ByteBuffer counts = stack.malloc(8).putInt(0, opaqueCommands).putInt(4, totalCommands);
			VK10.vkCmdPushConstants(cb, pipelines.second.layout, VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, counts);
			VK10.vkCmdDispatch(cb, groups(totalCommands), 1, 1);
			if (frame % STATS_INTERVAL == 0) {
				copyStats(cb, stack);
			}
			barrierToDraws(cb, stack);
		}
		finish(encoder, cb);
	}

	private static int groups(int count) {
		return (count + GROUP - 1) / GROUP;
	}

	private void finish(VulkanCommandEncoder encoder, VkCommandBuffer cb) {
		int result = VK10.vkEndCommandBuffer(cb);
		if (result != VK10.VK_SUCCESS) {
			throw new IllegalStateException("vkEndCommandBuffer failed: " + result);
		}
		encoder.execute(cb);
	}

	private static long vk(GpuBuffer buffer) {
		return ((VulkanGpuBuffer) buffer).vkBuffer();
	}

	private static void bind(VkCommandBuffer cb, MemoryStack stack, GpuCullPipelines.Pipeline pipeline,
			VkDescriptorImageInfo.Buffer image, GpuBuffer... buffers) {
		VK10.vkCmdBindPipeline(cb, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.handle);
		int first = image != null ? 1 : 0;
		VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(first + buffers.length, stack);
		if (image != null) {
			writes.get(0).sType$Default().dstBinding(0).descriptorCount(1)
				.descriptorType(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(image);
		}
		for (int i = 0; i < buffers.length; i++) {
			writes.get(first + i).sType$Default().dstBinding(first + i).descriptorCount(1).descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
				.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(vk(buffers[i])).offset(0L).range(VK10.VK_WHOLE_SIZE));
		}
		KHRPushDescriptor.vkCmdPushDescriptorSetKHR(cb, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.layout, 0, writes);
	}

	private static void barrierToCompute(VkCommandBuffer cb, MemoryStack stack) {
		barrier(cb, stack, VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK10.VK_ACCESS_SHADER_WRITE_BIT,
			VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK10.VK_ACCESS_SHADER_READ_BIT | VK10.VK_ACCESS_SHADER_WRITE_BIT);
	}

	/** What the compute steps wrote becomes visible to the indirect draws; the depth they read may be written again. */
	private static void barrierToDraws(VkCommandBuffer cb, MemoryStack stack) {
		barrier(cb, stack, VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK10.VK_ACCESS_SHADER_WRITE_BIT,
			VK10.VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT | VK10.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT, VK10.VK_ACCESS_INDIRECT_COMMAND_READ_BIT);
	}

	private static void barrier(VkCommandBuffer cb, MemoryStack stack, int fromStage, int fromAccess, int toStage, int toAccess) {
		VkMemoryBarrier.Buffer memory = VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(fromAccess).dstAccessMask(toAccess);
		VK10.vkCmdPipelineBarrier(cb, fromStage, toStage, 0, memory, null, null);
	}

	// ---- Buffers ---------------------------------------------------------------------------------

	private void ensureBuffers(GpuDevice device, int sectionTotal, int regionSlots) {
		if (history == null || history.isClosed() || regionSlots > historySlots) {
			close(history);
			historySlots = Math.max(INITIAL_REGION_SLOTS, Integer.highestOneBit(Math.max(1, regionSlots - 1)) << 1);
			history = device.createBuffer(() -> "Butter section visibility", USAGE_STORAGE | GpuBuffer.USAGE_COPY_DST,
				(long) historySlots * SECTIONS_PER_REGION * Integer.BYTES);
			historyFresh = true;
		}
		long stateBytes = (long) sectionTotal * Integer.BYTES;
		if (states == null || states.isClosed() || states.size() < stateBytes) {
			close(states);
			long bytes = Math.max(16384L, stateBytes * 2L);
			states = device.createBuffer(() -> "Butter visibility results", USAGE_STORAGE, bytes);
		}
		if (pyramid == null || pyramid.isClosed()) {
			long texels = 0L;
			for (int l = 0; l < GpuCullPipelines.LEVELS; l++) {
				texels += (long) (GpuCullPipelines.WIDTH >> l) * (GpuCullPipelines.HEIGHT >> l);
			}
			pyramid = device.createBuffer(() -> "Butter depth pyramid", USAGE_STORAGE, texels * Float.BYTES);
		}
		if (stats == null || stats.isClosed()) {
			stats = device.createBuffer(() -> "Butter visibility stats", USAGE_STORAGE | GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_COPY_SRC, STATS_BYTES);
			for (int i = 0; i < STATS_SLOTS; i++) {
				close(statsRead[i]);
				statsRead[i] = device.createBuffer(() -> "Butter visibility stats readback", GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST, STATS_BYTES);
				statsPending[i] = false;
			}
		}
	}

	private static void close(GpuBuffer buffer) {
		if (buffer != null && !buffer.isClosed()) {
			buffer.close(); // the backend keeps it until the GPU is done with it
		}
	}

	// ---- Stats and lifecycle ---------------------------------------------------------------------

	/** Reads the oldest sample (many submits old, so long finished) and copies this frame's into its place. */
	private void copyStats(VkCommandBuffer cb, MemoryStack stack) {
		int slot = (int) (frame / STATS_INTERVAL % STATS_SLOTS);
		GpuBuffer read = statsRead[slot];
		if (statsPending[slot]) {
			try (GpuBufferSlice.MappedView view = read.map(true, false)) {
				ByteBuffer data = view.data().order(ByteOrder.nativeOrder());
				sampledFrames++;
				tested += data.getInt(0);
				hidden += data.getInt(4);
				late += data.getInt(8);
				wasted += data.getInt(12);
			}
		}
		barrier(cb, stack, VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK10.VK_ACCESS_SHADER_WRITE_BIT,
			VK10.VK_PIPELINE_STAGE_TRANSFER_BIT, VK10.VK_ACCESS_TRANSFER_READ_BIT);
		VK10.vkCmdCopyBuffer(cb, vk(stats), vk(read), org.lwjgl.vulkan.VkBufferCopy.calloc(1, stack).size(STATS_BYTES));
		barrier(cb, stack, VK10.VK_PIPELINE_STAGE_TRANSFER_BIT, VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
			VK10.VK_PIPELINE_STAGE_HOST_BIT, VK10.VK_ACCESS_HOST_READ_BIT);
		statsPending[slot] = true;
	}

	/** The world or its regions were dropped; stale visibility is harmless, so only the frame state goes. */
	public void reset() {
		testedCommands = null;
		active = false;
		betweenPending = false;
	}

	/** Before the device goes away. */
	public void onDeviceClose() {
		if (compiling != null) {
			try {
				pipelines = compiling.join();
			} catch (Throwable ignored) {
			}
			compiling = null;
		}
		if (pipelines != null) {
			VK10.vkDeviceWaitIdle(pipelines.device);
			pipelines.destroy();
			pipelines = null;
		}
		payoff.close();
		close(history);
		close(states);
		close(pyramid);
		close(stats);
		for (GpuBuffer buffer : statsRead) {
			close(buffer);
		}
		supported = false;
	}

	private void trip(String stage, Throwable t) {
		active = false;
		betweenPending = false;
		testedCommands = null;
		if (!tripped) {
			tripped = true;
			// The commands may hold a culled frame's counts: have them built again.
			TerrainRenderRegionManager.getInstance().discardPreparedCommands();
			ButterClientMod.LOGGER.warn("[Butter] Occlusion culling on the GPU disabled after an error in {}; using the CPU one.", stage, t);
		}
	}

	public void onError(String stage, Throwable t) {
		trip(stage, t);
	}

	/** {culled frames, sampled frames, tested, hidden, drawn late by the second pass, drawn for nothing by the first}. */
	public long[] counters() {
		return new long[] {culledFrames, sampledFrames, tested, hidden, late, wasted};
	}

	public String statsText(long[] start, int frames) {
		long[] now = counters();
		long[] d = new long[now.length];
		for (int i = 0; i < now.length; i++) {
			d[i] = now[i] - (start != null && i < start.length ? start[i] : 0L);
		}
		if (!isAvailable()) {
			return String.format(Locale.ROOT, "GPU occlusion -> off%s%n", tripped ? " (after an error, see the log)" : "");
		}
		if (d[0] == 0L) {
			double[] ms = payoff.lastMillis();
			return String.format(Locale.ROOT, "GPU occlusion -> waiting: %s%n", GpuLimitMonitor.getInstance().isGpuLimited()
				? String.format(Locale.ROOT, "does not pay off here (terrain on the GPU: %.2f ms without, %.2f ms with)", ms[0], ms[1])
				: String.format(Locale.ROOT, "the GPU is not the limit (waiting for it: %.0f%% of the frame)", 100.0 * GpuLimitMonitor.getInstance().waitShare()));
		}
		double f = Math.max(1L, d[1]);
		return String.format(Locale.ROOT,
			"GPU occlusion -> frames culled: %d of %d | per frame: %.0f sections tested, %.0f hidden (%.1f%%), %.0f drawn in the second pass%n",
			d[0], frames, d[2] / f, d[3] / f, d[2] > 0 ? 100.0 * d[3] / d[2] : 0.0, d[4] / f);
	}
}
