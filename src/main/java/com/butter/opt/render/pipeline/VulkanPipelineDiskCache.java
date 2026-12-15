package com.butter.opt.render.pipeline;

import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import net.fabricmc.loader.api.FabricLoader;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Locale;

/**
 * A {@code VkPipelineCache} kept on disk between sessions.
 *
 * <p>The game creates every Vulkan pipeline with no pipeline cache, so the driver compiles each one
 * from scratch unless its own hidden disk cache still has it. Here one pipeline cache is created per
 * device, filled from {@code config/butter-cache/vulkan-pipeline-cache.bin} when that file was
 * written by the same GPU and driver (the header's vendor, device and cache UUID must match), handed
 * to every pipeline creation, and written back 30 s after the last new pipeline and when the device
 * closes. Polydium does the same, so this stays off while Polydium is installed.
 */
public final class VulkanPipelineDiskCache {
	private static final long SAVE_IDLE_NANOS = 30_000_000_000L;
	private static final int HEADER_SIZE = 32;

	private static VkDevice device;
	private static long cache;
	private static boolean failed;
	private static long created;
	private static long loadedBytes;
	private static long lastCreateNanos;
	private static boolean unsaved;

	private VulkanPipelineDiskCache() {
	}

	public static boolean isEnabled() {
		var config = ButterConfigManager.get();
		return config.general.modEnabled && config.pacing.vulkanPipelineDiskCache
			&& !FabricLoader.getInstance().isModLoaded("polydium");
	}

	private static Path file() {
		return FabricLoader.getInstance().getGameDir().resolve("config").resolve("butter-cache").resolve("vulkan-pipeline-cache.bin");
	}

	/** The cache handle to pass to {@code vkCreateGraphicsPipelines}, or the game's own value. */
	public static synchronized long cacheFor(VkDevice vkDevice, long original) {
		if (original != 0L || failed || !isEnabled()) {
			return original;
		}
		if (device != vkDevice) {
			if (device != null) {
				return original;
			}
			create(vkDevice);
			if (cache == 0L) {
				failed = true;
				return original;
			}
		}
		created++;
		unsaved = true;
		lastCreateNanos = System.nanoTime();
		return cache;
	}

	private static void create(VkDevice vkDevice) {
		ByteBuffer initial = null;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			byte[] data = null;
			Path path = file();
			if (Files.isRegularFile(path)) {
				data = Files.readAllBytes(path);
				if (!matches(vkDevice, data, stack)) {
					ButterClientMod.LOGGER.info("[Butter] Vulkan pipeline cache on disk is from another GPU or driver; starting a new one.");
					data = null;
				}
			}
			VkPipelineCacheCreateInfo info = VkPipelineCacheCreateInfo.calloc(stack).sType$Default();
			if (data != null && data.length > 0) {
				initial = MemoryUtil.memAlloc(data.length);
				initial.put(data).flip();
				info.pInitialData(initial);
				loadedBytes = data.length;
			}
			LongBuffer out = stack.callocLong(1);
			int result = VK10.vkCreatePipelineCache(vkDevice, info, null, out);
			if (result != VK10.VK_SUCCESS && initial != null) {
				info.pInitialData(null);
				loadedBytes = 0L;
				result = VK10.vkCreatePipelineCache(vkDevice, info, null, out);
			}
			if (result == VK10.VK_SUCCESS) {
				device = vkDevice;
				cache = out.get(0);
			} else {
				ButterClientMod.LOGGER.warn("[Butter] vkCreatePipelineCache failed ({}); pipelines are created without a cache.", result);
			}
		} catch (Exception e) {
			ButterClientMod.LOGGER.warn("[Butter] Could not set up the Vulkan pipeline cache.", e);
		} finally {
			if (initial != null) {
				MemoryUtil.memFree(initial);
			}
		}
	}

	private static boolean matches(VkDevice vkDevice, byte[] data, MemoryStack stack) {
		if (data.length < HEADER_SIZE) {
			return false;
		}
		ByteBuffer header = ByteBuffer.wrap(data).order(ByteOrder.nativeOrder());
		int headerSize = header.getInt(0);
		int version = header.getInt(4);
		if (headerSize < HEADER_SIZE || version != VK10.VK_PIPELINE_CACHE_HEADER_VERSION_ONE) {
			return false;
		}
		VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.calloc(stack);
		VK10.vkGetPhysicalDeviceProperties(vkDevice.getPhysicalDevice(), props);
		if (header.getInt(8) != props.vendorID() || header.getInt(12) != props.deviceID()) {
			return false;
		}
		byte[] uuid = new byte[VK10.VK_UUID_SIZE];
		props.pipelineCacheUUID().get(uuid);
		return Arrays.equals(uuid, Arrays.copyOfRange(data, 16, 16 + VK10.VK_UUID_SIZE));
	}

	/** Render thread, once per frame: write the cache out once pipeline creation has settled. */
	public static synchronized void onFrame() {
		if (unsaved && cache != 0L && System.nanoTime() - lastCreateNanos > SAVE_IDLE_NANOS) {
			save();
		}
	}

	/** Before the device is destroyed. */
	public static synchronized void onDeviceClose(VkDevice vkDevice) {
		if (cache == 0L || device != vkDevice) {
			return;
		}
		if (unsaved) {
			save();
		}
		VK10.vkDestroyPipelineCache(device, cache, null);
		cache = 0L;
		device = null;
	}

	private static void save() {
		unsaved = false;
		ByteBuffer buffer = null;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			PointerBuffer size = stack.callocPointer(1);
			if (VK10.vkGetPipelineCacheData(device, cache, size, null) != VK10.VK_SUCCESS || size.get(0) <= 0L) {
				return;
			}
			buffer = MemoryUtil.memAlloc((int) size.get(0));
			int result = VK10.vkGetPipelineCacheData(device, cache, size, buffer);
			if (result != VK10.VK_SUCCESS && result != VK10.VK_INCOMPLETE) {
				return;
			}
			byte[] bytes = new byte[(int) size.get(0)];
			buffer.get(0, bytes);
			Path path = file();
			Files.createDirectories(path.getParent());
			Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
			Files.write(tmp, bytes);
			Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (Exception e) {
			ButterClientMod.LOGGER.warn("[Butter] Could not save the Vulkan pipeline cache.", e);
		} finally {
			if (buffer != null) {
				MemoryUtil.memFree(buffer);
			}
		}
	}

	public static String statsText() {
		if (!isEnabled()) {
			return FabricLoader.getInstance().isModLoaded("polydium")
				? "Cache de pipelines Vulkan -> feito pelo Polydium" + System.lineSeparator()
				: "Cache de pipelines Vulkan -> desligado" + System.lineSeparator();
		}
		return String.format(Locale.ROOT, "Cache de pipelines Vulkan -> %s, %.1f KB lidos do disco, %d pipelines criados com ele%n",
			cache != 0L ? "ativo" : (failed ? "falhou" : "ainda não criado"), loadedBytes / 1024.0, created);
	}
}
