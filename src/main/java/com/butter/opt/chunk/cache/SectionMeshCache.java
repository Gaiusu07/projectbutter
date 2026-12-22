package com.butter.opt.chunk.cache;

import com.butter.api.vulkan.ButterVulkanApi;
import com.butter.config.ButterConfig;
import com.butter.config.ButterConfigManager;
import com.butter.core.ButterClientMod;
import com.butter.opt.chunk.LeafFaceCulling;
import com.butter.opt.chunk.mesh.ButterSectionSlice;
import com.butter.opt.chunk.mesh.FacingGroupsHolder;
import com.butter.opt.chunk.mesh.QuadFacingSorter;
import com.butter.opt.chunk.vertex.CompactTerrainCodec;
import com.butter.opt.quality.SmartTextureAnimationController;
import com.butter.opt.translucency.AsyncTranslucencySorter;
import com.butter.opt.translucency.TranslucentGeometryCollector;
import com.butter.opt.translucency.TranslucentSectionData;
import com.butter.opt.visibility.DirectionalVisGraph;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import net.fabricmc.loader.api.FabricLoader;
import net.jpountz.lz4.LZ4Compressor;
import net.jpountz.lz4.LZ4Factory;
import net.jpountz.lz4.LZ4SafeDecompressor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.storage.LevelResource;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

/**
 * Keeps finished section meshes, so a section that comes back (the player returns, changes
 * dimension, joins the world again) is copied instead of built.
 *
 * <p>A stored mesh is used only when everything it was built from is the same: every block of the
 * section and its border, the light of each block whose light was read, the blocks read further
 * out, and each biome colour that was used, plus the options that shape a mesh. Those are compared
 * by hash against the live world at the moment of use, which costs a small part of a build.
 * Sections whose look can depend on anything else (models that generate their faces, fluids drawn
 * by a mod, colours computed by a mod, block entity data) are never stored.
 *
 * <p>Build threads call {@link #begin}, then either get finished results from {@link #reuse} or
 * build as usual and hand them over in {@link #recordReads}, {@link #keepSortedLayer} and
 * {@link #finish}.
 */
public final class SectionMeshCache {
	private static final ChunkSectionLayer[] LAYERS = ChunkSectionLayer.values();
	private static final Direction[] DIRECTIONS = Direction.values();
	private static final int STRIDE = DefaultVertexFormat.BLOCK.getVertexSize();
	private static final long FLUSH_INTERVAL_NANOS = 15_000_000_000L;
	private static final long FLUSH_QUIET_NANOS = 10_000_000_000L;
	private static final long RELOAD_REBUILD_NANOS = 60_000_000_000L;
	private static final String FOLDER = "butter-mesh-cache";
	private static final SectionMeshCache INSTANCE = new SectionMeshCache();

	private static final LongAdder REUSED = new LongAdder();
	private static final LongAdder BUILT = new LongAdder();
	private static final LongAdder CHANGED = new LongAdder();

	private final ThreadLocal<Job> jobs = ThreadLocal.withInitial(Job::new);
	private final MeshStore store = new MeshStore(
		FabricLoader.getInstance().getGameDir().resolve(FOLDER),
		Math.clamp(Runtime.getRuntime().maxMemory() / 32, 32L << 20, 192L << 20));
	/** Dimensions of the joined world seen so far (render thread). */
	private final Map<String, MeshStore.Dimension> dimensions = new HashMap<>();
	private volatile Current current;
	private volatile BlockStateModelSet models;
	private ClientLevel seenLevel;
	private int seenRenderDistance = -1;
	private boolean trimmed = false;
	private boolean ownRebuild = false;
	/** Render thread: when a resource reload was seen whose own full rebuild has not come yet; 0 for none. */
	private long reloadSeenAt = 0L;
	private BlockStateModelSet rebuiltFor;
	private long lastFlush = 0L;
	private volatile boolean tripped = false;

	/** What build threads store into; replaced as a whole on the render thread. */
	private record Current(MeshStore.Dimension dimension, BlockStateModelSet models) {
	}

	/** One thread's section being built. */
	private static final class Job {
		private final LZ4Compressor compressor = LZ4Factory.fastestInstance().fastCompressor();
		private final LZ4SafeDecompressor decompressor = LZ4Factory.fastestInstance().safeDecompressor();
		private final Payload payload = new Payload();
		private byte[] packed = new byte[64 * 1024];
		private byte[] sorted = new byte[0];
		private int sortedBytes;
		private final MeshStore.Loaded loaded = new MeshStore.Loaded();
		private int boundsAt;
		private Current target;
		private long node;
		private int env;
		private long blocks1;
		private long blocks2;
		private long light;
		private long outer;
		private long tint;
		private boolean storing;
		private boolean reused;
	}

	private SectionMeshCache() {
	}

	public static SectionMeshCache getInstance() {
		return INSTANCE;
	}

	static long mix(long hash, long value) {
		long h = (hash ^ value) * 0x9E3779B97F4A7C15L;
		h ^= h >>> 32;
		h *= 0xD6E8FEB86659FD93L;
		return h ^ (h >>> 29);
	}

	private static boolean isWanted(ButterConfig config) {
		return config.general.modEnabled && config.vulkanChunk.meshCache;
	}

	// ---- render thread -------------------------------------------------------------------------

	/** Every client tick and before a chunk's files are asked for: follows the world, dimension, resources and options. */
	public void update(Minecraft mc) {
		try {
			ButterConfig config = ButterConfigManager.get();
			if (tripped || mc.level == null || !isWanted(config)) {
				if (current != null || !dimensions.isEmpty()) {
					leaveWorld();
				}
				seenLevel = null;
				return;
			}
			store.setDisk(config.vulkanChunk.meshCacheDisk, (long) config.vulkanChunk.meshCacheDiskMb << 20);
			BlockStateModelSet live = mc.getModelManager().getBlockStateModelSet();
			if (live != models) {
				resourcesChanged(mc, live);
			}
			if (mc.level != seenLevel || current == null) {
				seenLevel = mc.level;
				seenRenderDistance = mc.options.getEffectiveRenderDistance();
				enter(mc);
			}
			long now = System.nanoTime();
			if (now - lastFlush > FLUSH_INTERVAL_NANOS) {
				lastFlush = now;
				for (MeshStore.Dimension dimension : dimensions.values()) {
					store.flush(dimension, FLUSH_QUIET_NANOS);
				}
			}
		} catch (Throwable t) {
			trip("update", t);
		}
	}

	private void resourcesChanged(Minecraft mc, BlockStateModelSet live) {
		if (models != null && current != null && rebuiltFor != live) {
			reloadSeenAt = System.nanoTime();
		}
		current = null;
		models = live;
		for (MeshStore.Dimension dimension : dimensions.values()) {
			store.discard(dimension);
		}
		store.setResources(0L);
		long atlas = ResourcePrint.atlas(ResourcePrint.sprites(mc.getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS)));
		var packs = mc.getResourceManager().listPacks().toList();
		store.submit(() -> {
			long print = 0L;
			try {
				print = mix(ResourcePrint.content(packs), atlas);
			} catch (Exception e) {
				ButterClientMod.LOGGER.debug("[Butter] Resource packs could not be compared; meshes are not kept on disk.", e);
			}
			if (models == live) {
				store.setResources(print);
			}
		});
	}

	private void enter(Minecraft mc) {
		String world = worldName(mc);
		String name = mc.level.dimension().identifier().toString();
		MeshStore.Dimension dimension = dimensions.get(world + '|' + name);
		if (dimension == null) {
			Path folder = FabricLoader.getInstance().getGameDir().resolve(FOLDER)
				.resolve(world).resolve(Long.toHexString(ResourcePrint.hash(name)));
			dimension = new MeshStore.Dimension(folder, ResourcePrint.registry());
			dimensions.put(world + '|' + name, dimension);
			store.register(dimension);
		}
		if (!trimmed) {
			trimmed = true;
			store.submit(store::trim);
		}
		current = new Current(dimension, models);
	}

	/** Folder name of the world: a hash, so no server address is written to disk. */
	private static String worldName(Minecraft mc) {
		String id;
		if (mc.getSingleplayerServer() != null) {
			id = "local:" + mc.getSingleplayerServer().getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
		} else {
			id = "server:" + (mc.getCurrentServer() != null ? mc.getCurrentServer().ip : "?");
		}
		return Long.toHexString(ResourcePrint.hash(id));
	}

	private void leaveWorld() {
		current = null;
		for (MeshStore.Dimension dimension : dimensions.values()) {
			store.close(dimension);
		}
		dimensions.clear();
	}

	public void onClientStopping() {
		try {
			leaveWorld();
			store.await(5_000L);
		} catch (Throwable t) {
			ButterClientMod.LOGGER.debug("[Butter] Mesh cache not saved on exit.", t);
		}
	}

	/** A chunk arrived: have its saved meshes read before its sections are built. */
	public void onChunkLoaded(int chunkX, int chunkZ) {
		Minecraft mc = Minecraft.getInstance();
		if (current == null || mc.level != seenLevel) {
			update(mc);
		}
		Current now = current;
		if (now != null) {
			store.touch(now.dimension, MeshStore.tileKey(chunkX, chunkZ));
		}
	}

	/** Rebuilds all terrain for a change of Butter's own that stored meshes are already compared by. */
	public static void rebuildAll(Minecraft mc) {
		INSTANCE.ownRebuild = true;
		try {
			mc.levelExtractor.allChanged();
		} finally {
			INSTANCE.ownRebuild = false;
		}
	}

	/**
	 * Everything is about to be rebuilt. With the same world, render distance and resources someone
	 * asked for it (F3+A, a changed option of the game or a mod), so nothing kept from before may
	 * come back, in any world: what changed may be something the cache cannot see.
	 */
	public void onEverythingRebuilt(Minecraft mc) {
		int distance = mc.options.getEffectiveRenderDistance();
		Current now = current;
		// A resource reload ends with a rebuild of its own; the files are already compared by resources.
		boolean reload = reloadSeenAt != 0L && System.nanoTime() - reloadSeenAt < RELOAD_REBUILD_NANOS;
		reloadSeenAt = 0L;
		rebuiltFor = mc.getModelManager().getBlockStateModelSet();
		if (now != null && !ownRebuild && !reload && mc.level == seenLevel && distance == seenRenderDistance && rebuiltFor == models) {
			// A new target: sections being built right now started before the change and are not stored.
			current = new Current(now.dimension, models);
			for (MeshStore.Dimension dimension : dimensions.values()) {
				store.discard(dimension);
			}
			store.submit(store::deleteFiles);
		}
		seenRenderDistance = distance;
	}

	private void trip(String stage, Throwable error) {
		tripped = true;
		current = null;
		ButterClientMod.LOGGER.warn("[Butter] Mesh cache disabled after an error in {}.", stage, error);
	}

	// ---- build threads -------------------------------------------------------------------------

	/** Starts a section. Called for every build, also while the cache is off. True when a stored mesh may exist. */
	public boolean begin(SectionPos pos, ButterSectionSlice slice, BlockStateModelSet compilerModels, boolean ambientOcclusion, boolean cutoutLeaves, int lodLevel) {
		skip();
		Job job = jobs.get();
		job.sortedBytes = 0;
		Current now = current;
		if (now == null || now.models != compilerModels || ButterVulkanApi.isShaderBackendActive()
			|| ButterVulkanApi.getInstance().getBlockMaterialIdProvider() != null) {
			return false;
		}
		job.target = now;
		job.node = pos.asLong();
		job.env = environment(slice, ambientOcclusion, cutoutLeaves, lodLevel);
		slice.hashBlocks();
		job.blocks1 = slice.blockHash1();
		job.blocks2 = slice.blockHash2();
		return true;
	}

	/** An empty section: nothing to store or reuse. */
	public void skip() {
		Job job = jobs.get();
		job.storing = false;
		job.reused = false;
		job.target = null;
	}

	/** Everything else that shapes a mesh. */
	private static int environment(ButterSectionSlice slice, boolean ambientOcclusion, boolean cutoutLeaves, int lodLevel) {
		ButterConfig config = ButterConfigManager.get();
		long bits = lodLevel & 3;
		bits = bits << 1 | (ambientOcclusion ? 1 : 0);
		bits = bits << 1 | (cutoutLeaves ? 1 : 0);
		bits = bits << 1 | (CompactTerrainCodec.isActive() ? 1 : 0);
		bits = bits << 1 | (config.vulkanChunk.leanMeshCulling ? 1 : 0);
		bits = bits << 1 | (config.vulkanChunk.omitOccludedConnectedFaces ? 1 : 0);
		bits = bits << 1 | (config.vulkanChunk.opaqueTranslucentToSolid ? 1 : 0);
		bits = bits << 1 | (config.visibility.directionalFaceCulling ? 1 : 0);
		bits = bits << 2 | (LeafFaceCulling.mode & 3);
		long h = mix(3L, bits);
		for (Direction dir : DIRECTIONS) {
			h = mix(h, Float.floatToRawIntBits(slice.cardinalLighting().byFace(dir)));
		}
		return (int) (h ^ (h >>> 32));
	}

	/** Finished results from a stored mesh, or null when there is none or anything it was built from changed. */
	public SectionCompiler.Results reuse(ButterSectionSlice slice, SectionBufferBuilderPack pack, VertexSorting sorting) {
		Job job = jobs.get();
		MeshStore.Loaded entry = job.loaded;
		switch (store.get(job.target.dimension, job.node, job.blocks1, job.blocks2, job.env, entry)) {
			case NONE -> {
				return null;
			}
			case CHANGED -> {
				CHANGED.increment();
				return null;
			}
			case FOUND -> {
			}
		}
		SectionCompiler.Results results = new SectionCompiler.Results();
		try {
			job.payload.clear().room(entry.rawSize);
			byte[] raw = job.payload.array();
			if (job.decompressor.decompress(entry.data, 0, entry.size, raw, 0, entry.rawSize) != entry.rawSize) {
				throw new IllegalStateException("Stored mesh has another size");
			}
			ByteBuffer in = job.payload.reading(entry.rawSize);
			if (!slice.matchesReads(in, entry.light, entry.outer, entry.tint)) {
				CHANGED.increment();
				slice.beginReads();
				return null;
			}
			read(in, raw, results, job.node, pack, sorting);
			if (slice.hasBlockEntities()) {
				slice.collectBlockEntities(results.blockEntities);
			}
			job.reused = true;
			REUSED.increment();
			return results;
		} catch (RuntimeException e) {
			// A damaged entry: build the section, which replaces it.
			ButterClientMod.LOGGER.debug("[Butter] Stored mesh unreadable.", e);
			results.release();
			for (ChunkSectionLayer layer : LAYERS) {
				pack.buffer(layer).discard();
			}
			store.remove(job.target.dimension, job.node);
			slice.beginReads();
			return null;
		}
	}

	private static void read(ByteBuffer in, byte[] raw, SectionCompiler.Results results, long node, SectionBufferBuilderPack pack, VertexSorting sorting) {
		FacingGroupsHolder holder = (FacingGroupsHolder) (Object) results;
		holder.butter$setLodLevel(in.get());
		results.visibilitySet = DirectionalVisGraph.toVisibilitySet(in.getLong());
		holder.butter$setGeometryBounds(in.getLong());
		Identifier[] sprites = new Identifier[in.getShort()];
		for (int i = 0; i < sprites.length; i++) {
			int length = in.getShort();
			sprites[i] = Identifier.parse(new String(raw, in.position(), length, StandardCharsets.UTF_8));
			in.position(in.position() + length);
		}
		int compactMask = 0;
		TranslucentSectionData translucent = null;
		for (int n = in.get(); n > 0; n--) {
			ChunkSectionLayer layer = LAYERS[in.get()];
			boolean compact = in.get() != 0;
			int vertices = in.getInt();
			if (in.get() != 0) {
				int[] counts = new int[QuadFacingSorter.GROUP_COUNT];
				float[] planes = new float[DIRECTIONS.length];
				for (int i = 0; i < counts.length; i++) {
					counts[i] = in.getInt();
				}
				for (int i = 0; i < planes.length; i++) {
					planes[i] = in.getFloat();
				}
				holder.butter$facingGroups().put(layer, new QuadFacingSorter.Groups(counts, planes));
			}
			int bytes = vertices * (compact ? CompactTerrainCodec.STRIDE : STRIDE);
			if (vertices <= 0 || bytes > in.remaining()) {
				throw new IllegalStateException("Stored mesh is cut short");
			}
			ByteBufferBuilder builder = pack.buffer(layer);
			// A compacted mesh still spans its original size; the rest of it is never read.
			long address = builder.reserve(vertices * STRIDE);
			MemoryUtil.memByteBuffer(address, bytes).put(raw, in.position(), bytes);
			in.position(in.position() + bytes);
			MeshData mesh = new MeshData(builder.build(), new MeshData.DrawState(
				layer.vertexFormat(), vertices, PrimitiveTopology.QUADS.indexCount(vertices), PrimitiveTopology.QUADS, IndexType.least(vertices)));
			results.renderedLayers.put(layer, mesh);
			if (compact) {
				compactMask |= 1 << layer.ordinal();
			}
			if (layer == ChunkSectionLayer.TRANSLUCENT) {
				translucent = TranslucentGeometryCollector.collectFromMeshData(node, mesh);
				if (sorting != null) {
					results.transparencyState = mesh.sortQuads(builder, sorting);
				}
			}
		}
		holder.butter$setCompactLayerMask(compactMask);
		AsyncTranslucencySorter.getInstance().registerSectionData(node, translucent != null ? translucent : TranslucentSectionData.none(node));
		SmartTextureAnimationController.getInstance().registerSectionAnimatedSprites(node, sprites.length == 0 ? null : sprites);
	}

	/** After building, while the snapshot is still there: notes what was read, if the section can be stored at all. */
	public void recordReads(ButterSectionSlice slice, long visibility, int lodLevel, Collection<Identifier> sprites, boolean storable) {
		Job job = jobs.get();
		if (job.target == null) {
			return;
		}
		if (!storable || slice.hasForeignReads()) {
			store.remove(job.target.dimension, job.node);
			return;
		}
		job.payload.clear();
		slice.writeReads(job.payload.room(ButterSectionSlice.MAX_READS_BYTES));
		job.light = slice.lightHash();
		job.outer = slice.outerHash();
		job.tint = slice.tintHash();
		ByteBuffer out = job.payload.room(32);
		out.put((byte) lodLevel).putLong(visibility);
		job.boundsAt = out.position(); // only known later; finish() fills them in
		out.putLong(0L).putShort((short) sprites.size());
		for (Identifier sprite : sprites) {
			byte[] name = sprite.toString().getBytes(StandardCharsets.UTF_8);
			job.payload.room(2 + name.length).putShort((short) name.length).put(name);
		}
		job.storing = true;
	}

	/** Whether the current results came from the cache and need no further preparation. */
	public boolean isReused() {
		return jobs.get().reused;
	}

	/** Before compaction: the translucent layer is kept as built, since each use sorts it anew by the exact corners. */
	public void keepSortedLayer(SectionCompiler.Results results) {
		Job job = jobs.get();
		if (!job.storing) {
			return;
		}
		MeshData mesh = results.renderedLayers.get(ChunkSectionLayer.TRANSLUCENT);
		if (mesh != null) {
			int bytes = mesh.drawState().vertexCount() * STRIDE;
			ByteBuffer vertices = mesh.vertexBuffer();
			if (mesh.drawState().format() != DefaultVertexFormat.BLOCK || vertices.remaining() < bytes) {
				job.storing = false;
				return;
			}
			if (job.sorted.length < bytes) {
				job.sorted = new byte[Math.max(bytes, job.sorted.length * 2)];
			}
			vertices.get(vertices.position(), job.sorted, 0, bytes);
			job.sortedBytes = bytes;
		}
	}

	/** After everything else: compresses and stores the mesh. */
	public void finish(SectionCompiler.Results results) {
		Job job = jobs.get();
		if (!job.reused && job.target != null) {
			BUILT.increment();
		}
		if (!job.storing) {
			return;
		}
		job.storing = false;
		try {
			FacingGroupsHolder holder = (FacingGroupsHolder) (Object) results;
			job.payload.room(1).putLong(job.boundsAt, holder.butter$geometryBounds()).put((byte) results.renderedLayers.size());
			for (Map.Entry<ChunkSectionLayer, MeshData> e : results.renderedLayers.entrySet()) {
				ChunkSectionLayer layer = e.getKey();
				MeshData mesh = e.getValue();
				if (mesh.drawState().format() != DefaultVertexFormat.BLOCK || layer.vertexFormat() != DefaultVertexFormat.BLOCK) {
					return;
				}
				boolean sorted = layer == ChunkSectionLayer.TRANSLUCENT;
				boolean compact = !sorted && FacingGroupsHolder.isCompact(results, layer);
				int vertices = mesh.drawState().vertexCount();
				int bytes = vertices * (compact ? CompactTerrainCodec.STRIDE : STRIDE);
				ByteBuffer out = job.payload.room(64 + bytes);
				out.put((byte) layer.ordinal()).put((byte) (compact ? 1 : 0)).putInt(vertices);
				QuadFacingSorter.Groups groups = holder.butter$facingGroups().get(layer);
				out.put((byte) (groups != null ? 1 : 0));
				if (groups != null) {
					for (int count : groups.quadCounts()) {
						out.putInt(count);
					}
					for (float plane : groups.planes()) {
						out.putFloat(plane);
					}
				}
				if (sorted) {
					if (job.sortedBytes != bytes) {
						return;
					}
					out.put(job.sorted, 0, bytes);
				} else {
					ByteBuffer data = mesh.vertexBuffer();
					out.put(data.slice(data.position(), bytes));
				}
			}
			int size = job.payload.size();
			int bound = job.compressor.maxCompressedLength(size);
			if (job.packed.length < bound) {
				job.packed = new byte[bound];
			}
			int packed = job.compressor.compress(job.payload.array(), 0, size, job.packed, 0, bound);
			if (current != job.target) {
				return; // the world or the resources changed meanwhile
			}
			store.put(job.target.dimension, job.node, job.blocks1, job.blocks2, job.light, job.outer, job.tint,
				job.env, size, job.packed, packed);
		} catch (RuntimeException e) {
			ButterClientMod.LOGGER.debug("[Butter] Mesh not stored.", e);
		}
	}

	public String describe() {
		return String.format(Locale.ROOT, "reused=%d built=%d changed=%d memory=%.1f MB",
			REUSED.sum(), BUILT.sum(), CHANGED.sum(), store.memoryBytes() / 1048576.0);
	}
}
