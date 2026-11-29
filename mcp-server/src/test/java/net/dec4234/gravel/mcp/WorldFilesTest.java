package net.dec4234.gravel.mcp;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class WorldFilesTest {
	@TempDir
	Path run;
	Path world;
	WorldFiles files;

	private static final Nbt.Limits FULL = new Nbt.Limits(16, 100, 100, true);

	// ---------------------------------------------------------------- NBT writer for test data

	/** A compound from key, value pairs. Values: Byte, Short, Integer, Long, String, long[], List, Map. */
	static Map<String, Object> compound(Object... kv) {
		Map<String, Object> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	static byte[] nbt(Map<String, Object> root) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		DataOutputStream out = new DataOutputStream(bytes);
		out.writeByte(10);
		out.writeUTF("");
		writePayload(out, root);
		return bytes.toByteArray();
	}

	private static int type(Object v) {
		return switch (v) {
			case Byte b -> 1;
			case Short s -> 2;
			case Integer i -> 3;
			case Long l -> 4;
			case String s -> 8;
			case List<?> l -> 9;
			case Map<?, ?> m -> 10;
			case int[] a -> 11;
			case long[] a -> 12;
			default -> throw new IllegalArgumentException(v.getClass().toString());
		};
	}

	@SuppressWarnings("unchecked")
	private static void writePayload(DataOutputStream out, Object v) throws IOException {
		switch (v) {
			case Byte b -> out.writeByte(b);
			case Short s -> out.writeShort(s);
			case Integer i -> out.writeInt(i);
			case Long l -> out.writeLong(l);
			case String s -> out.writeUTF(s);
			case int[] a -> {
				out.writeInt(a.length);
				for (int x : a) {
					out.writeInt(x);
				}
			}
			case long[] a -> {
				out.writeInt(a.length);
				for (long x : a) {
					out.writeLong(x);
				}
			}
			case List<?> l -> {
				// Mixed types are saved like the game does: as compounds, with other values wrapped under "".
				boolean mixed = l.stream().map(WorldFilesTest::type).distinct().count() > 1;
				out.writeByte(l.isEmpty() ? 0 : mixed ? 10 : type(l.getFirst()));
				out.writeInt(l.size());
				for (Object e : l) {
					writePayload(out, mixed && !(e instanceof Map) ? compound("", e) : e);
				}
			}
			case Map<?, ?> m -> {
				for (Map.Entry<String, Object> e : ((Map<String, Object>) m).entrySet()) {
					out.writeByte(type(e.getValue()));
					out.writeUTF(e.getKey());
					writePayload(out, e.getValue());
				}
				out.writeByte(0);
			}
			default -> throw new IllegalArgumentException(v.getClass().toString());
		}
	}

	static byte[] gzip(byte[] data) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (OutputStream out = new GZIPOutputStream(bytes)) {
			out.write(data);
		}
		return bytes.toByteArray();
	}

	private static byte[] zlib(byte[] data) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (OutputStream out = new DeflaterOutputStream(bytes)) {
			out.write(data);
		}
		return bytes.toByteArray();
	}

	/** A region file with one zlib chunk at a local position. */
	private static byte[] region(int localX, int localZ, int timestamp, byte[] chunkNbt) throws IOException {
		byte[] data = zlib(chunkNbt);
		int sectors = (data.length + 5 + 4095) / 4096;
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		DataOutputStream out = new DataOutputStream(bytes);
		int slot = localX + localZ * 32;
		for (int i = 0; i < 1024; i++) {
			out.writeInt(i == slot ? (2 << 8) | sectors : 0);
		}
		for (int i = 0; i < 1024; i++) {
			out.writeInt(i == slot ? timestamp : 0);
		}
		out.writeInt(data.length + 1);
		out.writeByte(2);
		out.write(data);
		out.write(new byte[sectors * 4096 - data.length - 5]);
		return bytes.toByteArray();
	}

	/** A 26.x chunk: one section at Y=4 that is stone, with one oak_log (axis y) and air above y=72. */
	private static byte[] chunkNbt() throws IOException {
		// 4 bits per entry: 16 entries per long, 256 longs. Palette: 0 air, 1 stone, 2 oak_log[axis=y].
		long[] data = new long[256];
		for (int i = 0; i < 4096; i++) {
			int y = i / 256;
			int value = y < 8 ? 1 : 0;
			data[i / 16] |= (long) value << ((i % 16) * 4);
		}
		// Block 3,65,5 in chunk 0,0: local y 1, index (1*16+5)*16+3.
		int index = (16 + 5) * 16 + 3;
		data[index / 16] &= ~(0xFL << ((index % 16) * 4));
		data[index / 16] |= 2L << ((index % 16) * 4);
		List<Object> palette = List.of("minecraft:air", "minecraft:stone",
				compound("id", "minecraft:oak_log", "properties", compound("axis", "y")));
		return nbt(compound(
				"DataVersion", 5023,
				"Status", "minecraft:full",
				"xPos", 0, "zPos", 0,
				"sections", List.of(
						compound("Y", (byte) 3, "block_states", compound("palette", List.of("minecraft:air"))),
						compound("Y", (byte) 4,
								"block_states", compound("palette", palette, "data", data),
								"biomes", compound("palette", List.of("minecraft:plains")))),
				"block_entities", List.of(compound("id", "mymod:machine", "x", 3, "y", 65, "z", 5,
						"energy", 1200L))));
	}

	@BeforeEach
	void setUp() throws IOException {
		world = run.resolve("saves/test");
		Path dim = world.resolve("dimensions/minecraft/overworld");
		Files.createDirectories(dim.resolve("region"));
		Files.createDirectories(world.resolve("data/mymod"));
		Files.write(world.resolve("level.dat"), gzip(nbt(compound("Data", compound(
				"LevelName", "Test World",
				"Version", compound("Name", "26.3", "Id", 5023),
				"GameRules", compound("minecraft:keep_inventory", (byte) 1, "minecraft:random_tick_speed", 3))))));
		Files.write(world.resolve("data/mymod/network.dat"), gzip(nbt(compound("data", compound(
				"nodes", List.of(compound("pos", new int[] {1, 2, 3}, "power", 7)))))));
		Files.writeString(world.resolve("data/mymod/config.json"), "{\"enabled\": true, \"power\": {\"max\": 40}}");
		Files.write(dim.resolve("region/r.0.0.mca"), region(0, 0, 1_700_000_000, chunkNbt()));
		files = new WorldFiles(() -> run);
	}

	private static WorldFiles.View view(String path, String find) {
		return new WorldFiles.View(path, find, FULL, 0);
	}

	@Test
	void listWorldsReadsLevelDat() throws IOException {
		String out = files.listWorlds();
		assertTrue(out.contains("\"world\": \"test\""), out);
		assertTrue(out.contains("\"levelName\": \"Test World\""), out);
		assertTrue(out.contains("\"version\": \"26.3\""), out);
		assertTrue(out.contains("minecraft:overworld"), out);
	}

	@Test
	void listFilesShowsTree() throws IOException {
		String out = files.listFiles("test", null, 5, 100);
		assertTrue(out.contains("level.dat"), out);
		assertTrue(out.contains("network.dat"), out);
		assertTrue(out.contains("r.0.0.mca"), out);
	}

	@Test
	void readNbtWithPathAndFind() throws IOException {
		String all = files.readFile("test", "level.dat", view(null, null));
		assertTrue(all.contains("LevelName: \"Test World\""), all);
		assertTrue(all.contains("\"minecraft:keep_inventory\": 1b"), all);

		String part = files.readFile("test", "level.dat", view("Data.GameRules.\"minecraft:random_tick_speed\"", null));
		assertTrue(part.endsWith("3"), part);

		String found = files.readFile("test", "level.dat", view(null, "keep"));
		assertTrue(found.contains("Data.GameRules.\"minecraft:keep_inventory\" = 1b"), found);

		String mod = files.readFile("test", "data/mymod/network.dat", view("data.nodes[0].pos", null));
		assertTrue(mod.contains("[I; 1, 2, 3]"), mod);
	}

	@Test
	void readJson() throws IOException {
		String out = files.readFile("test", "data/mymod/config.json", view(null, null));
		assertTrue(out.contains("\"max\": 40"), out);
		String found = files.readFile("test", "data/mymod/config.json", view(null, "max"));
		assertTrue(found.contains("power.max = 40"), found);
	}

	@Test
	void readRejectsPathsOutsideWorld() {
		assertThrows(IllegalArgumentException.class, () -> files.readFile("test", "../../options.txt", view(null, null)));
		assertThrows(IllegalArgumentException.class, () -> files.readFile("../..", "level.dat", view(null, null)));
	}

	@Test
	void chunkSummaryCountsBlocks() throws IOException {
		String out = files.chunk("test", new WorldFiles.ChunkQuery(null, null, 0, 0, null, null, null, true),
				view(null, null));
		assertTrue(out.contains("\"minecraft:stone\": 2047"), out);
		assertTrue(out.contains("\"minecraft:air\": 2048"), out);
		assertTrue(out.contains("\"minecraft:oak_log\": 1"), out);
		assertTrue(out.contains("mymod:machine at 3 65 5"), out);
		assertTrue(out.contains("\"airOnlySections\": \"3\""), out);
	}

	@Test
	void blockAtDecodesPaletteAndBlockEntity() throws IOException {
		String log = files.chunk("test", new WorldFiles.ChunkQuery("overworld", "region", 0, 0, 3, 65, 5, true),
				view(null, null));
		assertTrue(log.contains("\"block\": \"minecraft:oak_log[axis=y]\""), log);
		assertTrue(log.contains("\"biome\": \"minecraft:plains\""), log);
		assertTrue(log.contains("energy: 1200L"), log);

		String stone = files.chunk("test", new WorldFiles.ChunkQuery(null, null, 0, 0, 0, 64, 0, true), view(null, null));
		assertTrue(stone.contains("\"block\": \"minecraft:stone\""), stone);
		String air = files.chunk("test", new WorldFiles.ChunkQuery(null, null, 0, 0, 0, 72, 0, true), view(null, null));
		assertTrue(air.contains("\"block\": \"minecraft:air\""), air);
	}

	@Test
	void chunkNbtWithFilterPath() throws IOException {
		String out = files.chunk("test", new WorldFiles.ChunkQuery(null, null, 0, 0, null, null, null, false),
				view("block_entities[id=mymod:machine].energy", null));
		assertTrue(out.endsWith("1200L"), out);
	}

	@Test
	void missingChunkAndDimensionHaveHelpfulErrors() {
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> files.chunk("test",
				new WorldFiles.ChunkQuery(null, null, 1, 0, null, null, null, true), view(null, null)));
		assertTrue(e.getMessage().contains("not saved"), e.getMessage());
		e = assertThrows(IllegalArgumentException.class, () -> files.chunk("test",
				new WorldFiles.ChunkQuery("nether", null, 0, 0, null, null, null, true), view(null, null)));
		assertTrue(e.getMessage().contains("minecraft:the_nether"), e.getMessage());
	}

	@Test
	void regionListsFilesAndChunks() throws IOException {
		String all = files.region("test", null, null, null, null, 10);
		assertTrue(all.contains("\"file\": \"r.0.0.mca\""), all);
		assertTrue(all.contains("\"chunks\": 1"), all);
		String one = files.region("test", null, null, 0, 0, 10);
		assertTrue(one.contains("\"chunkX\": 0"), one);
		assertTrue(one.contains("2023-11-14T22:13:20Z"), one);
	}

	@Test
	void legacyDimensionFolders() throws IOException {
		Path old = run.resolve("saves/old");
		Files.createDirectories(old.resolve("region"));
		Files.createDirectories(old.resolve("DIM-1/region"));
		Map<String, Path> dims = WorldFiles.dimensions(old);
		assertEquals(old, dims.get("minecraft:overworld"));
		assertEquals(old.resolve("DIM-1"), dims.get("minecraft:the_nether"));
	}

	@Test
	void paletteIndexHandlesWiderEntries() {
		// 5 bits: 12 entries per long; entry 13 is in the second long at offset 1.
		long[] data = new long[(4096 + 11) / 12];
		data[1] = 17L << 5;
		assertEquals(17, WorldFiles.paletteIndex(data, 13, 4096));
	}

	@Test
	void snbtLimitsCutLongLists() {
		Nbt.NbtList list = new Nbt.NbtList(3);
		for (int i = 0; i < 10; i++) {
			list.add(i);
		}
		assertEquals("[0, 1, 2, ... 7 more]", Nbt.toSnbt(list, new Nbt.Limits(4, 3, 3, true)));
		assertEquals("[L; 1L, ... 2 more]", Nbt.toSnbt(new long[] {1, 2, 3}, new Nbt.Limits(4, 3, 1, true)));
	}
}
