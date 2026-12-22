package com.butter.opt.visibility;

import com.butter.opt.modpack.ModCompatDetector;
import com.butter.config.ButterConfigManager;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * The visible sections that hold block entities to draw (chests, signs, ...). Vanilla looks through every visible
 * section for them each frame, thousands at long render distances, and nearly all have none. Butter keeps the
 * short list and rebuilds it when the visible sections change or a mesh with block entities comes or goes.
 */
public final class BlockEntitySections {
	private static final ObjectArrayList<SectionRenderDispatcher.RenderSection> SECTIONS = new ObjectArrayList<>();
	/** Meshes are swapped on worker threads too. */
	private static final AtomicInteger MESH_VERSION = new AtomicInteger();
	private static boolean stale = true;
	private static int seenMeshVersion;
	private static int seenSize;

	private BlockEntitySections() {
	}

	/** Render thread: the list of visible sections was filled again or cleared. */
	public static void onVisibleSectionsChanged() {
		stale = true;
		SECTIONS.clear();
	}

	/** Any thread, after the swap: the next frame must see the new mesh. */
	public static void onMeshSwapped(SectionMesh oldMesh, SectionMesh newMesh) {
		if (hasBlockEntities(oldMesh) || hasBlockEntities(newMesh)) {
			MESH_VERSION.incrementAndGet();
		}
	}

	/** Any thread: a section dropped its mesh. */
	public static void onMeshReset() {
		MESH_VERSION.incrementAndGet();
	}

	private static boolean hasBlockEntities(SectionMesh mesh) {
		return mesh != null && !mesh.getRenderableBlockEntities().isEmpty();
	}

	/** Render thread. {@code visible} itself when Butter does not see every change to it. */
	public static ObjectArrayList<SectionRenderDispatcher.RenderSection> of(ObjectArrayList<SectionRenderDispatcher.RenderSection> visible) {
		if (!ButterConfigManager.get().general.modEnabled || ModCompatDetector.getInstance().shouldYieldTerrainRendererToExternal()) {
			return visible;
		}
		int meshVersion = MESH_VERSION.get();
		if (stale || meshVersion != seenMeshVersion || visible.size() != seenSize) {
			SECTIONS.clear();
			for (int i = 0, n = visible.size(); i < n; i++) {
				SectionRenderDispatcher.RenderSection section = visible.get(i);
				if (hasBlockEntities(section.getSectionMesh())) {
					SECTIONS.add(section);
				}
			}
			stale = false;
			seenMeshVersion = meshVersion;
			seenSize = visible.size();
		}
		return SECTIONS;
	}
}
