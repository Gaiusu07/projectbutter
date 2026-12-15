package com.butter.core;

import com.butter.api.vulkan.BlockMaterialIdProvider;
import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.api.vulkan.PreparedTerrainPass;
import com.butter.api.vulkan.SectionGeometryListener;
import com.butter.api.vulkan.TerrainPassRequest;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * {@code /butter apitest}: exercises the shader-backend API the way a Vulkan shader loader would,
 * without one installed. {@code start} registers a material mapping (block registry id) and a
 * geometry listener and remeshes; {@code report} checks what arrived, prepares two extra terrain
 * passes from the player's position, and unregisters everything.
 */
public final class ButterApiSelfTest {
	private static final BlockMaterialIdProvider PROVIDER =
		state -> BuiltInRegistries.BLOCK.getId(state.getBlock());

	private static final AtomicLong uploads = new AtomicLong();
	private static final AtomicLong uploadsWithIds = new AtomicLong();
	private static final AtomicLong quadsWithIds = new AtomicLong();
	private static final AtomicLong misaligned = new AtomicLong();
	private static final AtomicLong nonDefaultIds = new AtomicLong();
	private static final AtomicLong moves = new AtomicLong();
	private static final AtomicLong removals = new AtomicLong();

	private static final SectionGeometryListener LISTENER = new SectionGeometryListener() {
		@Override
		public void onSectionLayerUploaded(long sectionNode, ChunkSectionLayer layer, long regionKey,
				int baseVertex, int vertexCount, int[] ids) {
			uploads.incrementAndGet();
			if (ids == null) {
				return;
			}
			uploadsWithIds.incrementAndGet();
			quadsWithIds.addAndGet(ids.length);
			if (ids.length * 4 != vertexCount) {
				misaligned.incrementAndGet();
			}
			for (int id : ids) {
				if (id > 0) {
					nonDefaultIds.incrementAndGet();
				}
			}
		}

		@Override
		public void onSectionLayerMoved(long sectionNode, ChunkSectionLayer layer, long regionKey, int newBaseVertex) {
			moves.incrementAndGet();
		}

		@Override
		public void onSectionRemoved(long sectionNode) {
			removals.incrementAndGet();
		}
	};

	private static boolean running;

	private ButterApiSelfTest() {
	}

	public static List<String> start() {
		List<String> out = new ArrayList<>();
		ButterVulkanApi api = ButterVulkanApi.getInstance();
		if (api.getBlockMaterialIdProvider() != null && !running) {
			out.add("Já existe um BlockMaterialIdProvider registrado por outro mod; teste não iniciado.");
			return out;
		}
		uploads.set(0);
		uploadsWithIds.set(0);
		quadsWithIds.set(0);
		misaligned.set(0);
		nonDefaultIds.set(0);
		moves.set(0);
		removals.set(0);
		api.setBlockMaterialIdProvider(PROVIDER);
		api.addSectionGeometryListener(LISTENER);
		running = true;
		Minecraft mc = Minecraft.getInstance();
		if (mc.levelExtractor != null) {
			mc.levelExtractor.allChanged();
		}
		out.add("Teste iniciado: mapeamento de material registrado e terreno sendo reconstruído.");
		out.add("Ande um pouco e use /butter apitest report em alguns segundos.");
		return out;
	}

	public static List<String> report() {
		List<String> out = new ArrayList<>();
		ButterVulkanApi api = ButterVulkanApi.getInstance();
		if (!running) {
			out.add("Nenhum teste em andamento; use /butter apitest start primeiro.");
			return out;
		}
		if (!com.butter.opt.chunk.region.TerrainRenderRegionManager.getInstance().ownsTerrainUploads()) {
			out.add("AVISO: o Butter não está dono do terreno agora (envio desarmado ou desligado); veja o latest.log.");
		}
		out.add(String.format("Uploads de seção: %d (com IDs: %d), quads com ID: %d, IDs de bloco reais: %d",
			uploads.get(), uploadsWithIds.get(), quadsWithIds.get(), nonDefaultIds.get()));
		out.add(String.format("Desalinhados: %d, movidos (desfragmentação): %d, removidos: %d",
			misaligned.get(), moves.get(), removals.get()));

		Minecraft mc = Minecraft.getInstance();
		Vec3 cam = mc.gameRenderer != null && mc.gameRenderer.mainCamera() != null
			? mc.gameRenderer.mainCamera().position()
			: null;
		if (cam != null) {
			out.add(describePass(api, TerrainPassRequest.builder("apitest-all")
				.origin(cam.x, cam.y, cam.z)
				.maxDistanceBlocks(96)
				.build()));
			out.add(describePass(api, TerrainPassRequest.builder("apitest-sun")
				.origin(cam.x, cam.y, cam.z)
				.maxDistanceBlocks(96)
				.orthographicViewDirection(new Vector3f(0.3f, -1.0f, 0.2f))
				.faceFilter(TerrainPassRequest.FaceFilter.TOWARD_VIEW)
				.build()));
		}

		api.removeSectionGeometryListener(LISTENER);
		if (api.getBlockMaterialIdProvider() == PROVIDER) {
			api.setBlockMaterialIdProvider(null);
		}
		running = false;
		boolean ok = uploadsWithIds.get() > 0 && misaligned.get() == 0 && nonDefaultIds.get() > 0;
		out.add(ok ? "Resultado: OK" : "Resultado: FALHOU (veja os números acima)");
		for (String line : out) {
			ButterClientMod.LOGGER.info("[Butter] apitest: {}", line);
		}
		return out;
	}

	private static String describePass(ButterVulkanApi api, TerrainPassRequest request) {
		PreparedTerrainPass pass = api.prepareTerrainPass(request);
		return String.format("Passe '%s': %d seções, %d comandos de desenho, %d quads cortados pela direção",
			request.label(), pass.sectionCount(), pass.drawCommandCount(), pass.quadsCulledByFacing());
	}
}
