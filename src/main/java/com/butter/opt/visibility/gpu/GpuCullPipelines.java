package com.butter.opt.visibility.gpu;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.KHRPushDescriptor;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;

/**
 * The compute pipelines of {@link GpuOcclusionCuller}. The game's render API has no compute, so they are made
 * straight on its Vulkan device, with the shader compiler and the features (push descriptors) it already uses.
 */
final class GpuCullPipelines {
	/** Depth pyramid: level 0 covers the screen with this many texels at any resolution; multiples of 16. */
	static final int WIDTH = 512;
	static final int HEIGHT = 288;
	static final int LEVELS = 5;

	final VkDevice device;
	final Pipeline first;
	final Pipeline depth;
	final Pipeline test;
	final Pipeline second;

	/** Compiles everything; safe on any thread. */
	GpuCullPipelines(VkDevice device) throws IOException {
		this.device = device;
		long compiler = Shaderc.shaderc_compiler_initialize();
		Pipeline a = null;
		Pipeline b = null;
		Pipeline c = null;
		Pipeline d = null;
		boolean done = false;
		try {
			a = new Pipeline(compiler, "cull_first", 3, false, 4);
			b = new Pipeline(compiler, "cull_depth", 2, true, 0);
			c = new Pipeline(compiler, "cull_test", 6, false, 96);
			d = new Pipeline(compiler, "cull_second", 2, false, 8);
			done = true;
		} finally {
			Shaderc.shaderc_compiler_release(compiler);
			if (!done) {
				destroy(a, b, c, d);
			}
		}
		first = a;
		depth = b;
		test = c;
		second = d;
	}

	void destroy() {
		destroy(first, depth, test, second);
	}

	private void destroy(Pipeline... pipelines) {
		for (Pipeline p : pipelines) {
			if (p != null) {
				p.destroy();
			}
		}
	}

	private static void check(int result, String what) {
		if (result != VK10.VK_SUCCESS) {
			throw new IllegalStateException(what + " failed: " + result);
		}
	}

	final class Pipeline {
		private long setLayout;
		long layout;
		long handle;

		/** Binding 0 is a sampled texture when {@code texture} is set; every other binding is a storage buffer. */
		Pipeline(long compiler, String name, int bindings, boolean texture, int pushBytes) throws IOException {
			long module = 0L;
			boolean done = false;
			try (MemoryStack stack = MemoryStack.stackPush()) {
				LongBuffer out = stack.mallocLong(1);
				module = module(compiler, name, stack, out);
				VkDescriptorSetLayoutBinding.Buffer slots = VkDescriptorSetLayoutBinding.calloc(bindings, stack);
				for (int i = 0; i < bindings; i++) {
					slots.get(i).binding(i).descriptorCount(1).stageFlags(VK10.VK_SHADER_STAGE_COMPUTE_BIT)
						.descriptorType(texture && i == 0 ? VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER : VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
				}
				check(VK10.vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
					.flags(KHRPushDescriptor.VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR).pBindings(slots), null, out), "vkCreateDescriptorSetLayout");
				setLayout = out.get(0);
				VkPipelineLayoutCreateInfo layoutInfo = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default().pSetLayouts(stack.longs(setLayout));
				if (pushBytes > 0) {
					layoutInfo.pPushConstantRanges(VkPushConstantRange.calloc(1, stack).stageFlags(VK10.VK_SHADER_STAGE_COMPUTE_BIT).size(pushBytes));
				}
				check(VK10.vkCreatePipelineLayout(device, layoutInfo, null, out), "vkCreatePipelineLayout");
				layout = out.get(0);
				VkComputePipelineCreateInfo.Buffer info = VkComputePipelineCreateInfo.calloc(1, stack).sType$Default().layout(layout);
				info.stage().sType$Default().stage(VK10.VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main"));
				check(VK10.vkCreateComputePipelines(device, VK10.VK_NULL_HANDLE, info, null, out), "vkCreateComputePipelines");
				handle = out.get(0);
				done = true;
			} finally {
				if (module != 0L) {
					VK10.vkDestroyShaderModule(device, module, null);
				}
				if (!done) {
					destroy();
				}
			}
		}

		private long module(long compiler, String name, MemoryStack stack, LongBuffer out) throws IOException {
			String code;
			try (InputStream in = GpuCullPipelines.class.getResourceAsStream("/assets/butter/gpu/" + name + ".comp")) {
				if (in == null) {
					throw new IOException("missing shader " + name);
				}
				code = new String(in.readAllBytes(), StandardCharsets.UTF_8);
			}
			long options = Shaderc.shaderc_compile_options_initialize();
			long result = 0L;
			try {
				Shaderc.shaderc_compile_options_set_target_env(options, Shaderc.shaderc_target_env_vulkan, Shaderc.shaderc_env_version_vulkan_1_2);
				Shaderc.shaderc_compile_options_set_optimization_level(options, Shaderc.shaderc_optimization_level_performance);
				Shaderc.shaderc_compile_options_add_macro_definition(options, "WIDTH", Integer.toString(WIDTH));
				Shaderc.shaderc_compile_options_add_macro_definition(options, "HEIGHT", Integer.toString(HEIGHT));
				Shaderc.shaderc_compile_options_add_macro_definition(options, "LEVELS", Integer.toString(LEVELS));
				result = Shaderc.shaderc_compile_into_spv(compiler, code, Shaderc.shaderc_compute_shader, name, "main", options);
				if (Shaderc.shaderc_result_get_compilation_status(result) != Shaderc.shaderc_compilation_status_success) {
					throw new IllegalStateException(name + ": " + Shaderc.shaderc_result_get_error_message(result));
				}
				ByteBuffer spirv = Shaderc.shaderc_result_get_bytes(result);
				check(VK10.vkCreateShaderModule(device, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(spirv), null, out), "vkCreateShaderModule");
				return out.get(0);
			} finally {
				if (result != 0L) {
					Shaderc.shaderc_result_release(result);
				}
				Shaderc.shaderc_compile_options_release(options);
			}
		}

		private void destroy() {
			if (handle != 0L) {
				VK10.vkDestroyPipeline(device, handle, null);
			}
			if (layout != 0L) {
				VK10.vkDestroyPipelineLayout(device, layout, null);
			}
			if (setLayout != 0L) {
				VK10.vkDestroyDescriptorSetLayout(device, setLayout, null);
			}
			handle = layout = setLayout = 0L;
		}
	}
}
