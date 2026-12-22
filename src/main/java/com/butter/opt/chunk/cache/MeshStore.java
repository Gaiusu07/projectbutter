package com.butter.opt.chunk.cache;

import com.butter.core.ButterClientMod;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.SectionPos;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import java.util.zip.CRC32C;

/**
 * Compressed section meshes, in memory and on disk, in tiles of 4x4 chunks. Whatever is stored here
 * is only a candidate: {@link SectionMeshCache} compares everything a mesh was built from before
 * using it, so an old or foreign file can cost time but not show wrong terrain.
 *
 * <p>All file work happens on one low-priority thread. Build threads never wait for it: a tile that
 * has not been read yet simply holds nothing.
 */
final class MeshStore {
	private static final int MAGIC = 0x42544D32; // "BTM2"
	private static final int HEADER = 4 + 8 + 4 + 4 + 8;
	private static final int ENTRY_HEADER = 8 * 6 + 4 * 3;
	private static final int MAX_FILE = 256 << 20;
	private static final int MAX_RAW = 16 << 20;
	private static final String SUFFIX = ".mesh";
	private static final long TRIM_EVERY_BYTES = 32L << 20;

	/**
	 * One section: hashes of what it was built from, and the compressed deps and mesh. Those bytes lie
	 * outside the Java heap, where they would be copied around by every garbage collection. They are
	 * freed when the entry leaves its tile and only touched while holding the tile's lock.
	 */
	private record Entry(long blocks1, long blocks2, long light, long outer, long tint, int env, int rawSize, long address, int size) {
		int bytes() {
			return size + 96;
		}

		void free() {
			MemoryUtil.nmemFree(address);
		}
	}

	/** One thread's copy of an entry, reused for the next one. */
	static final class Loaded {
		long light;
		long outer;
		long tint;
		int rawSize;
		int size;
		byte[] data = new byte[64 * 1024];
	}

	enum Lookup {
		NONE, CHANGED, FOUND
	}

	static final class Tile {
		final Dimension dimension;
		final long key;
		private final Long2ObjectOpenHashMap<Entry> entries = new Long2ObjectOpenHashMap<>();
		private boolean loaded;
		private boolean dirty;
		private long changedAt;
		private volatile long usedAt = System.nanoTime();
		private boolean dropped;

		private Tile(Dimension dimension, long key) {
			this.dimension = dimension;
			this.key = key;
		}
	}

	/** The tiles of one dimension of one world. */
	static final class Dimension {
		final Path folder;
		/** Identifies the block registry of this session; files written under another are not read. */
		final long registry;
		private final ConcurrentHashMap<Long, Tile> tiles = new ConcurrentHashMap<>();

		Dimension(Path folder, long registry) {
			this.folder = folder;
			this.registry = registry;
		}
	}

	private final Path root;
	private final long memoryLimit;
	private final AtomicLong memory = new AtomicLong();
	private final AtomicBoolean evicting = new AtomicBoolean();
	private final ExecutorService io;
	private volatile boolean disk;
	private volatile long diskLimit;
	/** What the saved meshes depend on besides the world: mods and resource packs. 0 while unknown. */
	private volatile long resources = 0L;
	private long writtenSinceTrim = 0L;
	private ByteBuffer fileBuffer;

	MeshStore(Path root, long memoryLimit) {
		this.root = root;
		this.memoryLimit = memoryLimit;
		ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), task -> {
			Thread thread = new Thread(task, "Butter Mesh Cache");
			thread.setDaemon(true);
			thread.setPriority(Thread.MIN_PRIORITY);
			return thread;
		});
		pool.allowCoreThreadTimeOut(true);
		this.io = pool;
	}

	static long tileKey(int chunkX, int chunkZ) {
		return ((long) (chunkX >> 2) << 32) | ((chunkZ >> 2) & 0xFFFFFFFFL);
	}

	private static long tileOf(long node) {
		return tileKey(SectionPos.x(node), SectionPos.z(node));
	}

	void setDisk(boolean enabled, long limitBytes) {
		this.disk = enabled;
		this.diskLimit = limitBytes;
	}

	void setResources(long value) {
		this.resources = value;
	}

	long memoryBytes() {
		return memory.get();
	}

	void submit(Runnable task) {
		io.execute(() -> {
			try {
				task.run();
			} catch (Throwable t) {
				ButterClientMod.LOGGER.warn("[Butter] Mesh cache file work failed.", t);
			}
		});
	}

	/** Makes sure the tile exists and, when new, that its file gets read. */
	Tile touch(Dimension dimension, long tileKey) {
		Tile tile = dimension.tiles.get(tileKey);
		if (tile == null) {
			Tile fresh = new Tile(dimension, tileKey);
			tile = dimension.tiles.putIfAbsent(tileKey, fresh);
			if (tile == null) {
				tile = fresh;
				if (disk) {
					submit(() -> load(fresh));
				}
			}
		}
		return tile;
	}

	/** Copies the section's entry into {@code out} when it was built from these blocks and settings. */
	Lookup get(Dimension dimension, long node, long blocks1, long blocks2, int env, Loaded out) {
		Tile tile = dimension.tiles.get(tileOf(node));
		if (tile == null) {
			return Lookup.NONE;
		}
		tile.usedAt = System.nanoTime();
		synchronized (tile) {
			Entry entry = tile.entries.get(node);
			if (entry == null) {
				return Lookup.NONE;
			}
			if (entry.env != env || entry.blocks1 != blocks1 || entry.blocks2 != blocks2) {
				return Lookup.CHANGED;
			}
			if (out.data.length < entry.size) {
				out.data = new byte[Math.max(entry.size, out.data.length * 2)];
			}
			MemoryUtil.memByteBuffer(entry.address, entry.size).get(0, out.data, 0, entry.size);
			out.light = entry.light;
			out.outer = entry.outer;
			out.tint = entry.tint;
			out.rawSize = entry.rawSize;
			out.size = entry.size;
			return Lookup.FOUND;
		}
	}

	void put(Dimension dimension, long node, long blocks1, long blocks2, long light, long outer, long tint, int env, int rawSize, byte[] data, int size) {
		long address = MemoryUtil.nmemAlloc(size);
		if (address == 0L) {
			return;
		}
		MemoryUtil.memByteBuffer(address, size).put(0, data, 0, size);
		Entry entry = new Entry(blocks1, blocks2, light, outer, tint, env, rawSize, address, size);
		while (true) {
			Tile tile = touch(dimension, tileOf(node));
			synchronized (tile) {
				if (tile.dropped) {
					continue; // evicted meanwhile: the map holds another by now
				}
				Entry old = tile.entries.put(node, entry);
				memory.addAndGet(entry.bytes() - (old != null ? old.bytes() : 0));
				if (old != null) {
					old.free();
				}
				tile.dirty = true;
				tile.changedAt = System.nanoTime();
			}
			tile.usedAt = System.nanoTime();
			break;
		}
		if (memory.get() > memoryLimit && evicting.compareAndSet(false, true)) {
			submit(this::evict);
		}
	}

	void remove(Dimension dimension, long node) {
		Tile tile = dimension.tiles.get(tileOf(node));
		if (tile == null) {
			return;
		}
		synchronized (tile) {
			Entry old = tile.entries.remove(node);
			if (old != null) {
				memory.addAndGet(-old.bytes());
				old.free();
				tile.dirty = true;
			}
		}
	}

	/** Forgets what is in memory without writing it: it was built with resources that are gone. */
	void discard(Dimension dimension) {
		for (Tile tile : new ArrayList<>(dimension.tiles.values())) {
			drop(tile);
		}
	}

	private void drop(Tile tile) {
		synchronized (tile) {
			if (tile.dropped) {
				return;
			}
			tile.dropped = true;
			for (Entry entry : tile.entries.values()) {
				memory.addAndGet(-entry.bytes());
				entry.free();
			}
			tile.entries.clear();
			tile.dirty = false;
		}
		tile.dimension.tiles.remove(tile.key, tile);
	}

	/** Writes the changed tiles that have been quiet for a while; all of them when {@code quietNanos} is 0. */
	void flush(Dimension dimension, long quietNanos) {
		submit(() -> {
			long now = System.nanoTime();
			for (Tile tile : dimension.tiles.values()) {
				boolean write;
				synchronized (tile) {
					write = tile.dirty && now - tile.changedAt >= quietNanos;
				}
				if (write) {
					save(tile);
				}
			}
		});
	}

	/** Waits for the queued file work, for at most {@code millis}. */
	void await(long millis) {
		try {
			io.submit(() -> { }).get(millis, TimeUnit.MILLISECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (Exception ignored) {
			// Files are written whole or not at all, so leaving in the middle is safe.
		}
	}

	private final ConcurrentHashMap<Dimension, Boolean> dimensions = new ConcurrentHashMap<>();

	void register(Dimension dimension) {
		dimensions.put(dimension, Boolean.TRUE);
	}

	/** Leaves a world: writes what is left, then frees its memory. */
	void close(Dimension dimension) {
		flush(dimension, 0L);
		submit(() -> {
			discard(dimension);
			dimensions.remove(dimension);
		});
	}

	// ---- file thread ---------------------------------------------------------------------------

	private void evict() {
		try {
			List<Tile> tiles = new ArrayList<>();
			for (Dimension dimension : dimensions.keySet()) {
				tiles.addAll(dimension.tiles.values());
			}
			// Read once: a tile used while sorting must not change the order half way.
			record Aged(Tile tile, long age) {
			}
			long now = System.nanoTime();
			List<Aged> aged = new ArrayList<>(tiles.size());
			for (Tile tile : tiles) {
				aged.add(new Aged(tile, now - tile.usedAt));
			}
			aged.sort(Comparator.comparingLong(Aged::age).reversed());
			long target = memoryLimit - memoryLimit / 8;
			for (Aged old : aged) {
				if (memory.get() <= target) {
					break;
				}
				save(old.tile);
				drop(old.tile);
			}
		} finally {
			evicting.set(false);
		}
	}

	private Path file(Tile tile) {
		return tile.dimension.folder.resolve((int) (tile.key >> 32) + "." + (int) tile.key + SUFFIX);
	}

	private static long fingerprint(long resources, Dimension dimension) {
		return SectionMeshCache.mix(resources, dimension.registry);
	}

	private void load(Tile tile) {
		long res = resources;
		synchronized (tile) {
			if (tile.loaded || tile.dropped) {
				return;
			}
			tile.loaded = true;
		}
		if (!disk || res == 0L) {
			return;
		}
		Path path = file(tile);
		ByteBuffer bytes;
		try (FileChannel file = FileChannel.open(path, StandardOpenOption.READ)) {
			long size = file.size();
			if (size > MAX_FILE) {
				return;
			}
			bytes = fileBuffer((int) size);
			while (bytes.hasRemaining()) {
				if (file.read(bytes) < 0) {
					return;
				}
			}
			bytes.flip();
		} catch (NoSuchFileException none) {
			return;
		} catch (IOException e) {
			ButterClientMod.LOGGER.debug("[Butter] Mesh cache file unreadable.", e);
			return;
		}
		Long2ObjectOpenHashMap<Entry> read = parse(bytes, fingerprint(res, tile.dimension));
		if (read == null) {
			return; // another version, other mods or packs, or damaged: replaced by the next save
		}
		touchFile(path);
		synchronized (tile) {
			if (tile.dropped || resources != res) {
				free(read);
				return;
			}
			long added = 0L;
			for (Long2ObjectMap.Entry<Entry> e : read.long2ObjectEntrySet()) {
				// Built in this session: newer than the file.
				if (tile.entries.putIfAbsent(e.getLongKey(), e.getValue()) == null) {
					added += e.getValue().bytes();
				} else {
					e.getValue().free();
				}
			}
			memory.addAndGet(added);
		}
		if (memory.get() > memoryLimit && evicting.compareAndSet(false, true)) {
			evict();
		}
	}

	/** The file's age decides what the size limit deletes first, so reading counts as use. */
	private static void touchFile(Path path) {
		try {
			long now = System.currentTimeMillis();
			if (now - Files.getLastModifiedTime(path).toMillis() > TimeUnit.HOURS.toMillis(6)) {
				Files.setLastModifiedTime(path, FileTime.fromMillis(now));
			}
		} catch (IOException ignored) {
			// Only the order of deletion depends on it.
		}
	}

	private static void free(Long2ObjectOpenHashMap<Entry> entries) {
		for (Entry entry : entries.values()) {
			entry.free();
		}
	}

	/** A cleared buffer for one whole file, used by the file thread only and kept for the next one. */
	private ByteBuffer fileBuffer(int size) {
		if (fileBuffer == null || fileBuffer.capacity() < size) {
			MemoryUtil.memFree(fileBuffer);
			fileBuffer = null;
			fileBuffer = MemoryUtil.memAlloc(Math.max(size, 1 << 20));
		}
		return fileBuffer.clear().limit(size).order(ByteOrder.LITTLE_ENDIAN);
	}

	private static Long2ObjectOpenHashMap<Entry> parse(ByteBuffer in, long fingerprint) {
		int length = in.remaining();
		if (length < HEADER) {
			return null;
		}
		if (in.getInt() != MAGIC || in.getLong() != fingerprint) {
			return null;
		}
		int count = in.getInt();
		int body = in.getInt();
		long crc = in.getLong();
		if (body != length - HEADER || count < 0 || (long) count * ENTRY_HEADER > body || crc(in, HEADER, body) != crc) {
			return null;
		}
		Long2ObjectOpenHashMap<Entry> entries = new Long2ObjectOpenHashMap<>(count);
		for (int i = 0; i < count; i++) {
			if (in.remaining() < ENTRY_HEADER) {
				free(entries);
				return null;
			}
			long node = in.getLong();
			long blocks1 = in.getLong();
			long blocks2 = in.getLong();
			long light = in.getLong();
			long outer = in.getLong();
			long tint = in.getLong();
			int env = in.getInt();
			int rawSize = in.getInt();
			int size = in.getInt();
			if (size < 0 || size > in.remaining() || rawSize < 0 || rawSize > MAX_RAW) {
				free(entries);
				return null;
			}
			long address = MemoryUtil.nmemAlloc(size);
			if (address == 0L) {
				free(entries);
				return null;
			}
			MemoryUtil.memByteBuffer(address, size).put(0, in, in.position(), size);
			in.position(in.position() + size);
			Entry twice = entries.put(node, new Entry(blocks1, blocks2, light, outer, tint, env, rawSize, address, size));
			if (twice != null) {
				twice.free();
			}
		}
		return entries;
	}

	private static long crc(ByteBuffer bytes, int offset, int length) {
		CRC32C crc = new CRC32C();
		crc.update(bytes.slice(offset, length));
		return crc.getValue();
	}

	private void save(Tile tile) {
		long res = resources;
		if (!disk || res == 0L) {
			return;
		}
		load(tile); // a tile that was never read must not replace its file with less
		ByteBuffer out;
		synchronized (tile) {
			if (!tile.dirty || tile.dropped || resources != res) {
				return;
			}
			long body = 0L;
			for (Entry entry : tile.entries.values()) {
				body += ENTRY_HEADER + entry.size;
			}
			if (body + HEADER > MAX_FILE) {
				tile.dirty = false;
				return;
			}
			out = fileBuffer(HEADER + (int) body);
			out.position(HEADER);
			for (Long2ObjectMap.Entry<Entry> e : tile.entries.long2ObjectEntrySet()) {
				Entry entry = e.getValue();
				out.putLong(e.getLongKey()).putLong(entry.blocks1).putLong(entry.blocks2).putLong(entry.light)
					.putLong(entry.outer).putLong(entry.tint).putInt(entry.env).putInt(entry.rawSize)
					.putInt(entry.size).put(MemoryUtil.memByteBuffer(entry.address, entry.size));
			}
			out.putInt(0, MAGIC).putLong(4, fingerprint(res, tile.dimension)).putInt(12, tile.entries.size())
				.putInt(16, (int) body).putLong(20, crc(out, HEADER, (int) body));
			tile.dirty = false;
			out.flip();
		}
		int written = out.remaining();
		Path path = file(tile);
		Path temp = path.resolveSibling(path.getFileName() + ".tmp");
		try {
			Files.createDirectories(path.getParent());
			try (FileChannel file = FileChannel.open(temp, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
				while (out.hasRemaining()) {
					file.write(out);
				}
			}
			Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
			writtenSinceTrim += written;
		} catch (IOException e) {
			ButterClientMod.LOGGER.warn("[Butter] Could not write the mesh cache ({}); it stays in memory only.", e.toString());
			disk = false;
			return;
		}
		if (writtenSinceTrim > TRIM_EVERY_BYTES) {
			trim();
		}
	}

	/** Deletes the files not used for longest until the folder fits the limit. */
	void trim() {
		trimTo(diskLimit);
	}

	/** Deletes every saved mesh, of all worlds. */
	void deleteFiles() {
		trimTo(0L);
	}

	/** Touches only this cache's own files. */
	private void trimTo(long limit) {
		writtenSinceTrim = 0L;
		record Saved(Path path, long size, long time) {
		}
		List<Saved> files = new ArrayList<>();
		long total = 0L;
		if (!Files.isDirectory(root)) {
			return;
		}
		try (Stream<Path> walk = Files.walk(root, 3)) {
			for (Path path : (Iterable<Path>) walk::iterator) {
				String name = path.getFileName().toString();
				if (!name.endsWith(SUFFIX) && !name.endsWith(SUFFIX + ".tmp")) {
					continue;
				}
				BasicFileAttributes info = Files.readAttributes(path, BasicFileAttributes.class);
				if (info.isRegularFile()) {
					files.add(new Saved(path, info.size(), info.lastModifiedTime().toMillis()));
					total += info.size();
				}
			}
			if (total <= limit) {
				return;
			}
			files.sort(Comparator.comparingLong(Saved::time));
			long target = limit - limit / 10;
			for (Saved old : files) {
				if (total <= target) {
					break;
				}
				Files.deleteIfExists(old.path);
				total -= old.size;
			}
		} catch (IOException | java.io.UncheckedIOException e) {
			ButterClientMod.LOGGER.debug("[Butter] Mesh cache clean-up skipped.", e);
		}
	}
}
