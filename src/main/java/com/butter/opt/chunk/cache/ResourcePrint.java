package com.butter.opt.chunk.cache;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.world.level.block.Block;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32C;

/**
 * Numbers that change whenever a saved mesh could come out different although the blocks are the
 * same: another mod or mod version, other models, or textures laid out differently.
 */
final class ResourcePrint {
	private ResourcePrint() {
	}

	/** Position and kind of every block texture: meshes hold texture coordinates (render thread). */
	static long atlas(Map<Identifier, TextureAtlasSprite> sprites) {
		long sum = sprites.size();
		for (Map.Entry<Identifier, TextureAtlasSprite> e : sprites.entrySet()) {
			TextureAtlasSprite s = e.getValue();
			long h = hash(e.getKey().toString());
			h = SectionMeshCache.mix(h, ((long) s.getX() << 32) | s.getY());
			h = SectionMeshCache.mix(h, ((long) s.contents().width() << 32) | s.contents().height());
			h = SectionMeshCache.mix(h, ((long) Float.floatToRawIntBits(s.getU1()) << 32) | Float.floatToRawIntBits(s.getV1()));
			var t = s.contents().transparency();
			h = SectionMeshCache.mix(h, (t.hasTransparent() ? 1 : 0) | (t.hasTranslucent() ? 2 : 0) | (s.isAnimated() ? 4 : 0));
			sum += h; // order of the map does not matter
		}
		return sum;
	}

	/** Which number each block has in this session (servers may renumber mod blocks). */
	static long registry() {
		long h = 1L;
		for (Block block : BuiltInRegistries.BLOCK) {
			h = SectionMeshCache.mix(h, hash(BuiltInRegistries.BLOCK.getKey(block).toString()));
			h = SectionMeshCache.mix(h, ((long) Block.getId(block.defaultBlockState()) << 32) | block.getStateDefinition().getPossibleStates().size());
		}
		return h;
	}

	/** Mods and resource packs (file thread; reads models of packs that are not part of a mod). */
	static long content(List<PackResources> packs) throws IOException {
		long h = 2L;
		for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
			long m = hash(mod.getMetadata().getId() + "@" + mod.getMetadata().getVersion().getFriendlyString());
			if (mod.getOrigin().getKind() == ModOrigin.Kind.PATH) {
				for (Path path : mod.getOrigin().getPaths()) {
					if (Files.isRegularFile(path)) {
						m = SectionMeshCache.mix(m, Files.size(path));
						m = SectionMeshCache.mix(m, Files.getLastModifiedTime(path).toMillis());
					}
				}
			}
			h += m;
		}
		for (PackResources pack : packs) {
			h = SectionMeshCache.mix(h, hash(pack.packId()));
			String type = pack.getClass().getName();
			if (type.startsWith("net.fabricmc.") || type.equals("net.minecraft.server.packs.VanillaPackResources")) {
				continue; // inside a mod or the game, already counted by version and file
			}
			long[] sum = {0L};
			for (String namespace : pack.getNamespaces(PackType.CLIENT_RESOURCES)) {
				for (String kind : new String[] {"blockstates", "models"}) {
					pack.listResources(PackType.CLIENT_RESOURCES, namespace, kind, (id, supplier) -> {
						try (InputStream in = supplier.get()) {
							CRC32C crc = new CRC32C();
							crc.update(in.readAllBytes());
							sum[0] += SectionMeshCache.mix(hash(id.toString()), crc.getValue());
						} catch (IOException e) {
							throw new UncheckedIOException(e);
						}
					});
				}
			}
			h = SectionMeshCache.mix(h, sum[0]);
		}
		return h;
	}

	static Map<Identifier, TextureAtlasSprite> sprites(TextureAtlas atlas) {
		return ((com.butter.mixin.chunk.TextureAtlasSpritesAccessor) atlas).butter$texturesByName();
	}

	static long hash(String text) {
		long h = 0xCBF29CE484222325L;
		for (int i = 0; i < text.length(); i++) {
			h = (h ^ text.charAt(i)) * 0x100000001B3L;
		}
		return h;
	}
}
