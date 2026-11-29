package net.dec4234.gravel.mcp;

import com.google.gson.GsonBuilder;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Reads singleplayer world saves from disk with no game code: level.dat and other NBT files, JSON and text
 * files, and chunks in region files (.mca). It works when the game is stopped or crashed.
 */
final class WorldFiles {
	private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().serializeNulls().disableHtmlEscaping().create();
	static final List<String> KINDS = List.of("region", "entities", "poi");
	private static final int SECTOR = 4096;

	/** The game folder. It can change: launch_minecraft can run the game in a different project. */
	private final Supplier<Path> runDir;

	WorldFiles(Supplier<Path> runDir) {
		this.runDir = runDir;
	}

	Path savesDir() {
		return runDir.get().resolve("saves");
	}

	/** How much NBT to show, and how long the answer can be. */
	record View(String nbtPath, String find, Nbt.Limits limits, int maxChars) {
	}

	// ---------------------------------------------------------------- worlds and files

	/** All worlds in the saves folder, newest first. */
	String listWorlds() throws IOException {
		Path saves = savesDir();
		JsonObject result = new JsonObject();
		result.addProperty("savesDir", saves.toString());
		JsonArray worlds = new JsonArray();
		if (Files.isDirectory(saves)) {
			List<Path> dirs;
			try (Stream<Path> s = Files.list(saves)) {
				dirs = s.filter(p -> Files.isRegularFile(p.resolve("level.dat")))
						.sorted(Comparator.comparing(WorldFiles::modified).reversed()).toList();
			}
			for (Path dir : dirs) {
				JsonObject w = new JsonObject();
				w.addProperty("world", dir.getFileName().toString());
				w.addProperty("modified", modified(dir.resolve("level.dat")).toString());
				try {
					Object data = Nbt.select(Nbt.read(Files.readAllBytes(dir.resolve("level.dat"))).value(), "Data");
					if (data instanceof Nbt.Compound c) {
						addIfPresent(w, "levelName", c, "LevelName");
						if (c.get("Version") instanceof Nbt.Compound v) {
							addIfPresent(w, "version", v, "Name");
						}
						addIfPresent(w, "dataVersion", c, "DataVersion");
					}
				} catch (IOException | RuntimeException e) {
					w.addProperty("levelDatError", e.getMessage());
				}
				w.add("dimensions", toArray(dimensions(dir).keySet()));
				worlds.add(w);
			}
		}
		result.add("worlds", worlds);
		if (worlds.isEmpty()) {
			result.addProperty("note", "No worlds found. join_world creates one.");
		}
		return PRETTY.toJson(result);
	}

	/** The files in a world (or a folder in it), as a tree with sizes. */
	String listFiles(String world, String sub, int depth, int maxEntries) throws IOException {
		Path root = worldDir(world);
		Path start = inside(root, sub == null ? "" : sub);
		if (!Files.isDirectory(start)) {
			throw new IllegalArgumentException("Not a folder: " + start);
		}
		StringBuilder sb = new StringBuilder();
		sb.append("World folder: ").append(root).append('\n');
		sb.append("Dimensions: ");
		dimensions(root).forEach((id, dir) -> sb.append(id).append(" (").append(rel(root, dir)).append(") "));
		sb.append("\n\n").append(rel(root, start).isEmpty() ? "." : rel(root, start)).append("/\n");
		int[] budget = {Math.max(1, maxEntries)};
		tree(sb, start, 1, Math.max(1, depth), budget);
		if (budget[0] <= 0) {
			sb.append("(output cut at ").append(maxEntries).append(" entries; use path or depth to narrow it)\n");
		}
		sb.append("\nRead a file with action=read and its path. Region files (.mca) open with action=chunk or region.");
		return sb.toString();
	}

	private void tree(StringBuilder sb, Path dir, int level, int maxDepth, int[] budget) throws IOException {
		List<Path> children;
		try (Stream<Path> s = Files.list(dir)) {
			children = s.sorted(Comparator.comparing((Path p) -> !Files.isDirectory(p))
					.thenComparing(p -> p.getFileName().toString())).toList();
		}
		String pad = "  ".repeat(level);
		// Many files of one type (region files, player files) show as one line.
		Map<String, List<Path>> byExt = new TreeMap<>();
		for (Path c : children) {
			if (Files.isRegularFile(c)) {
				byExt.computeIfAbsent(extension(c), k -> new ArrayList<>()).add(c);
			}
		}
		for (Path c : children) {
			if (budget[0] <= 0) {
				return;
			}
			if (Files.isDirectory(c)) {
				budget[0]--;
				long count;
				try (Stream<Path> s = Files.list(c)) {
					count = s.count();
				}
				sb.append(pad).append(c.getFileName()).append("/");
				if (level >= maxDepth) {
					sb.append(" (").append(count).append(count == 1 ? " entry)" : " entries)");
				}
				sb.append('\n');
				if (level < maxDepth) {
					tree(sb, c, level + 1, maxDepth, budget);
				}
				continue;
			}
			List<Path> same = byExt.get(extension(c));
			if (same != null && same.size() > 8) {
				if (same.getFirst().equals(c)) {
					budget[0]--;
					long total = 0;
					Instant newest = Instant.EPOCH;
					for (Path p : same) {
						total += Files.size(p);
						Instant m = modified(p);
						newest = m.isAfter(newest) ? m : newest;
					}
					sb.append(pad).append(same.size()).append(" *").append(extension(c)).append(" files, ")
							.append(size(total)).append(", newest ").append(newest).append(" (for example ")
							.append(c.getFileName()).append(")\n");
				}
				continue;
			}
			budget[0]--;
			sb.append(pad).append(c.getFileName()).append("  ").append(size(Files.size(c))).append("  ")
					.append(modified(c)).append('\n');
		}
	}

	/** Reads one file in a world: NBT as SNBT, JSON pretty printed, text as it is. */
	String readFile(String world, String path, View view) throws IOException {
		if (path == null || path.isBlank()) {
			throw new IllegalArgumentException("read needs path, a file in the world such as level.dat, "
					+ "players/data/<uuid>.dat or data/minecraft/game_rules.dat. Use action=list to see the files.");
		}
		Path root = worldDir(world);
		Path file = inside(root, path);
		if (Files.isDirectory(file)) {
			throw new IllegalArgumentException(path + " is a folder. Use action=list with this path.");
		}
		if (!Files.isRegularFile(file)) {
			throw new IllegalArgumentException("No file " + rel(root, file) + " in world " + root.getFileName()
					+ ". Use action=list to see the files.");
		}
		String ext = extension(file);
		String header = "File: " + file + " (" + size(Files.size(file)) + ", modified " + modified(file) + ")\n";
		if (ext.equals(".mca") || ext.equals(".mcc")) {
			throw new IllegalArgumentException(path + " is a region file. Use action=region to list its chunks, "
					+ "or action=chunk to read one.");
		}
		byte[] bytes = Files.readAllBytes(file);
		if (ext.equals(".json") || ext.equals(".mcmeta")) {
			JsonElement json = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
			if (view.find() != null && !view.find().isBlank()) {
				return header + findInJson(json, view.find(), view.limits().items() * 4);
			}
			return cut(header + PRETTY.toJson(json), view.maxChars());
		}
		if (ext.equals(".txt") || ext.equals(".log") || ext.equals(".properties") || ext.equals(".md")) {
			return cut(header + new String(bytes, StandardCharsets.UTF_8), view.maxChars());
		}
		if (ext.equals(".png") || ext.equals(".lock") || ext.equals(".jar") || ext.equals(".zip")) {
			return header + "Binary file, not shown. First bytes: " + hex(bytes, 16);
		}
		Nbt.Root nbt;
		try {
			nbt = Nbt.read(bytes);
		} catch (IOException e) {
			return header + "Not NBT, JSON or text (" + e.getMessage() + "). First bytes: " + hex(bytes, 32);
		}
		return cut(header + nbtView(nbt.value(), view), view.maxChars());
	}

	// ---------------------------------------------------------------- dimensions and regions

	/**
	 * The dimension folders in a world, by id. Since 26.1 all are in dimensions/<namespace>/<path>. Older saves
	 * have the overworld in the world folder, the nether in DIM-1 and the end in DIM1.
	 */
	static Map<String, Path> dimensions(Path world) throws IOException {
		Map<String, Path> dims = new LinkedHashMap<>();
		Path base = world.resolve("dimensions");
		if (Files.isDirectory(base)) {
			try (Stream<Path> namespaces = Files.list(base)) {
				for (Path ns : namespaces.filter(Files::isDirectory).sorted().toList()) {
					try (Stream<Path> paths = Files.walk(ns, 4)) {
						for (Path d : paths.filter(p -> !p.equals(ns) && Files.isDirectory(p) && isDimensionDir(p))
								.sorted().toList()) {
							String id = ns.getFileName() + ":" + ns.relativize(d).toString().replace('\\', '/');
							dims.putIfAbsent(id, d);
						}
					}
				}
			}
		}
		if (Files.isDirectory(world.resolve("region"))) {
			dims.putIfAbsent("minecraft:overworld", world);
		}
		if (Files.isDirectory(world.resolve("DIM-1"))) {
			dims.putIfAbsent("minecraft:the_nether", world.resolve("DIM-1"));
		}
		if (Files.isDirectory(world.resolve("DIM1"))) {
			dims.putIfAbsent("minecraft:the_end", world.resolve("DIM1"));
		}
		return dims;
	}

	private static boolean isDimensionDir(Path p) {
		for (String k : List.of("region", "entities", "poi", "data")) {
			if (Files.isDirectory(p.resolve(k))) {
				return true;
			}
		}
		return false;
	}

	/** The dimension folder for an id such as overworld, nether, end or mymod:sky. */
	Path dimensionDir(Path world, String dimension) throws IOException {
		String id = normalizeDimension(dimension);
		Map<String, Path> dims = dimensions(world);
		Path dir = dims.get(id);
		if (dir == null) {
			throw new IllegalArgumentException("World " + world.getFileName() + " has no saved dimension " + id
					+ ". Saved dimensions: " + String.join(", ", dims.keySet()));
		}
		return dir;
	}

	static String normalizeDimension(String dimension) {
		if (dimension == null || dimension.isBlank()) {
			return "minecraft:overworld";
		}
		String d = dimension.trim().toLowerCase(Locale.ROOT);
		d = switch (d) {
			case "nether", "the_nether", "dim-1" -> "minecraft:the_nether";
			case "end", "the_end", "dim1" -> "minecraft:the_end";
			case "overworld" -> "minecraft:overworld";
			default -> d;
		};
		return d.contains(":") ? d : "minecraft:" + d;
	}

	static String kind(String kind) {
		String k = kind == null || kind.isBlank() ? "region" : kind.trim().toLowerCase(Locale.ROOT);
		if (k.equals("blocks") || k.equals("terrain")) {
			k = "region";
		}
		if (!KINDS.contains(k)) {
			throw new IllegalArgumentException("kind must be region (blocks), entities or poi, not '" + kind + "'");
		}
		return k;
	}

	/** One chunk slot in a region file header. */
	record Slot(int localX, int localZ, int sectorOffset, int sectorCount, int timestamp) {
		boolean present() {
			return sectorOffset >= 2 && sectorCount > 0;
		}
	}

	static List<Slot> readHeader(Path regionFile) throws IOException {
		List<Slot> slots = new ArrayList<>(1024);
		try (RandomAccessFile f = new RandomAccessFile(regionFile.toFile(), "r")) {
			if (f.length() < 2 * SECTOR) {
				return slots;
			}
			byte[] head = new byte[2 * SECTOR];
			f.readFully(head);
			for (int i = 0; i < 1024; i++) {
				int loc = readInt(head, i * 4);
				int time = readInt(head, SECTOR + i * 4);
				slots.add(new Slot(i & 31, i >> 5, loc >>> 8, loc & 0xFF, time));
			}
		}
		return slots;
	}

	/** Lists the region files of a dimension, or the chunks in one region file. */
	String region(String world, String dimension, String kind, Integer regionX, Integer regionZ, int limit)
			throws IOException {
		Path root = worldDir(world);
		Path dimDir = dimensionDir(root, dimension);
		String k = kind(kind);
		Path folder = dimDir.resolve(k);
		JsonObject result = new JsonObject();
		result.addProperty("world", root.getFileName().toString());
		result.addProperty("dimension", normalizeDimension(dimension));
		result.addProperty("folder", folder.toString());
		if (!Files.isDirectory(folder)) {
			result.addProperty("note", "No " + k + " folder: nothing of this kind is saved in this dimension yet.");
			return PRETTY.toJson(result);
		}
		if (regionX == null || regionZ == null) {
			List<Path> files;
			try (Stream<Path> s = Files.list(folder)) {
				files = s.filter(p -> p.getFileName().toString().matches("r\\.-?\\d+\\.-?\\d+\\.mca")).sorted().toList();
			}
			JsonArray regions = new JsonArray();
			for (Path f : files) {
				String[] parts = f.getFileName().toString().split("\\.");
				int rx = Integer.parseInt(parts[1]);
				int rz = Integer.parseInt(parts[2]);
				long chunks = readHeader(f).stream().filter(Slot::present).count();
				JsonObject r = new JsonObject();
				r.addProperty("file", f.getFileName().toString());
				r.addProperty("chunks", chunks);
				r.addProperty("chunkX", (rx * 32) + ".." + (rx * 32 + 31));
				r.addProperty("chunkZ", (rz * 32) + ".." + (rz * 32 + 31));
				r.addProperty("blockX", (rx * 512) + ".." + (rx * 512 + 511));
				r.addProperty("blockZ", (rz * 512) + ".." + (rz * 512 + 511));
				r.addProperty("size", size(Files.size(f)));
				r.addProperty("modified", modified(f).toString());
				regions.add(r);
			}
			result.addProperty("regionFiles", files.size());
			result.add("regions", regions);
			return PRETTY.toJson(result);
		}
		Path file = folder.resolve("r." + regionX + "." + regionZ + ".mca");
		result.addProperty("file", file.getFileName().toString());
		if (!Files.isRegularFile(file)) {
			result.addProperty("note", "No such region file: no chunk in it is saved.");
			return PRETTY.toJson(result);
		}
		List<Slot> present = readHeader(file).stream().filter(Slot::present)
				.sorted(Comparator.comparingInt(Slot::timestamp).reversed()).toList();
		result.addProperty("chunks", present.size());
		JsonArray list = new JsonArray();
		for (Slot s : present.subList(0, Math.min(present.size(), Math.max(0, limit)))) {
			JsonObject c = new JsonObject();
			c.addProperty("chunkX", regionX * 32 + s.localX());
			c.addProperty("chunkZ", regionZ * 32 + s.localZ());
			c.addProperty("sizeKb", s.sectorCount() * 4);
			c.addProperty("saved", Instant.ofEpochSecond(Integer.toUnsignedLong(s.timestamp())).toString());
			list.add(c);
		}
		result.addProperty("shown", list.size() + " (newest saved first)");
		result.add("chunkList", list);
		return PRETTY.toJson(result);
	}

	/** The raw NBT of one chunk and facts from its region file. */
	record ChunkData(Path file, int chunkX, int chunkZ, int compression, int length, boolean external,
			Instant saved, Object nbt) {
	}

	ChunkData loadChunk(Path dimDir, String kind, int chunkX, int chunkZ) throws IOException {
		Path folder = dimDir.resolve(kind);
		int rx = Math.floorDiv(chunkX, 32);
		int rz = Math.floorDiv(chunkZ, 32);
		Path file = folder.resolve("r." + rx + "." + rz + ".mca");
		if (!Files.isRegularFile(file)) {
			throw new IllegalArgumentException("Chunk " + chunkX + "," + chunkZ + " is not saved: there is no "
					+ rel(dimDir, file) + ". Use action=region to see the saved regions.");
		}
		int lx = Math.floorMod(chunkX, 32);
		int lz = Math.floorMod(chunkZ, 32);
		Slot slot = readHeader(file).get(lx + lz * 32);
		if (!slot.present()) {
			throw new IllegalArgumentException("Chunk " + chunkX + "," + chunkZ + " is not saved in "
					+ file.getFileName() + ". Use action=region with region_x " + rx + " and region_z " + rz
					+ " to see the saved chunks.");
		}
		byte[] data;
		int compression;
		int length;
		try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r")) {
			f.seek((long) slot.sectorOffset() * SECTOR);
			length = f.readInt();
			compression = f.readUnsignedByte();
			if (length < 1 || length > slot.sectorCount() * SECTOR) {
				throw new IOException("Bad chunk length " + length + " in " + file.getFileName());
			}
			data = new byte[length - 1];
			f.readFully(data);
		}
		boolean external = (compression & 0x80) != 0;
		if (external) {
			compression &= 0x7F;
			Path mcc = folder.resolve("c." + chunkX + "." + chunkZ + ".mcc");
			if (!Files.isRegularFile(mcc)) {
				throw new IOException("The chunk is stored in " + mcc.getFileName() + ", but that file is missing.");
			}
			data = Files.readAllBytes(mcc);
		}
		byte[] raw = switch (compression) {
			case 1, 2 -> Nbt.decompress(data);
			case 3 -> data;
			case 4 -> throw new IOException("The chunk uses LZ4 compression (region-file-compression=lz4), which "
					+ "this reader does not support. Use deflate in server.properties.");
			case 127 -> throw new IOException("The chunk uses a custom compression from a mod.");
			default -> throw new IOException("Unknown chunk compression type " + compression);
		};
		return new ChunkData(file, chunkX, chunkZ, compression, length, external,
				Instant.ofEpochSecond(Integer.toUnsignedLong(slot.timestamp())), Nbt.readUncompressed(raw).value());
	}

	/** What action=chunk should show. y with block x and z gives the block there. */
	record ChunkQuery(String dimension, String kind, int chunkX, int chunkZ, Integer blockX, Integer blockY,
			Integer blockZ, boolean summary) {
	}

	String chunk(String world, ChunkQuery q, View view) throws IOException {
		Path root = worldDir(world);
		Path dimDir = dimensionDir(root, q.dimension());
		String k = kind(q.kind());
		ChunkData c = loadChunk(dimDir, k, q.chunkX(), q.chunkZ());
		StringBuilder sb = new StringBuilder();
		sb.append("Chunk ").append(c.chunkX()).append(',').append(c.chunkZ()).append(" (blocks ")
				.append(c.chunkX() * 16).append("..").append(c.chunkX() * 16 + 15).append(", ")
				.append(c.chunkZ() * 16).append("..").append(c.chunkZ() * 16 + 15).append(") in ")
				.append(normalizeDimension(q.dimension())).append(", ").append(k).append(" file ")
				.append(rel(root, c.file())).append("\nSaved ").append(c.saved()).append(", ")
				.append(size(c.length())).append(" compressed (")
				.append(switch (c.compression()) {
					case 1 -> "gzip";
					case 2 -> "zlib";
					default -> "none";
				}).append(c.external() ? ", in an external .mcc file" : "").append(")\n\n");
		if (q.blockY() != null && k.equals("region")) {
			sb.append(PRETTY.toJson(blockAt(c.nbt(), q.blockX(), q.blockY(), q.blockZ())));
			return cut(sb.toString(), view.maxChars());
		}
		if (q.summary() && (view.nbtPath() == null || view.nbtPath().isBlank())
				&& (view.find() == null || view.find().isBlank())) {
			JsonObject s = switch (k) {
				case "entities" -> entitiesSummary(c.nbt());
				case "poi" -> poiSummary(c.nbt());
				default -> chunkSummary(c.nbt());
			};
			sb.append(PRETTY.toJson(s));
			sb.append("\n\nSet summary=false (or nbt_path, find) to see the NBT.");
			return cut(sb.toString(), view.maxChars());
		}
		sb.append(nbtView(c.nbt(), view));
		return cut(sb.toString(), view.maxChars());
	}

	// ---------------------------------------------------------------- chunk decoding

	/** The block state and biome at a block position, and its block entity if it has one. */
	static JsonObject blockAt(Object chunk, int x, int y, int z) {
		JsonObject result = new JsonObject();
		result.addProperty("position", x + " " + y + " " + z);
		Nbt.Compound section = sectionFor(chunk, Math.floorDiv(y, 16));
		if (section == null) {
			result.addProperty("block", "minecraft:air");
			result.addProperty("note", "No saved section at this height (it is all air, or out of the world height).");
			return result;
		}
		int index = (Math.floorMod(y, 16) * 16 + Math.floorMod(z, 16)) * 16 + Math.floorMod(x, 16);
		if (section.get("block_states") instanceof Nbt.Compound states) {
			Object state = paletteValue(states, index, 4096);
			result.addProperty("block", stateText(state));
			if (properties(state) instanceof Nbt.Compound props) {
				JsonObject p = new JsonObject();
				props.forEach((key, v) -> p.addProperty(key, Nbt.plain(v)));
				result.add("properties", p);
			}
		}
		if (section.get("biomes") instanceof Nbt.Compound biomes) {
			int bi = (Math.floorMod(y, 16) / 4 * 4 + Math.floorMod(z, 16) / 4) * 4 + Math.floorMod(x, 16) / 4;
			result.addProperty("biome", Nbt.plain(paletteValue(biomes, bi, 64)));
		}
		if (chunk instanceof Nbt.Compound c && c.get("block_entities") instanceof Nbt.NbtList bes) {
			for (Object be : bes) {
				if (be instanceof Nbt.Compound b && intOf(b.get("x")) == x && intOf(b.get("y")) == y
						&& intOf(b.get("z")) == z) {
					result.addProperty("blockEntity", Nbt.toSnbt(b, new Nbt.Limits(8, 30, 16, true)));
				}
			}
		}
		return result;
	}

	private static Nbt.Compound sectionFor(Object chunk, int sectionY) {
		if (chunk instanceof Nbt.Compound c && c.get("sections") instanceof Nbt.NbtList sections) {
			for (Object s : sections) {
				if (s instanceof Nbt.Compound sc && sc.get("Y") instanceof Number n && n.intValue() == sectionY) {
					return sc;
				}
			}
		}
		return null;
	}

	/**
	 * The palette entry at an index of a paletted container (block_states or biomes). The bits per entry come
	 * from the data length: entries do not cross long boundaries, so each long holds floor(64 / bits) entries.
	 */
	static Object paletteValue(Nbt.Compound container, int index, int entries) {
		if (!(container.get("palette") instanceof Nbt.NbtList palette) || palette.isEmpty()) {
			return null;
		}
		if (!(container.get("data") instanceof long[] data) || data.length == 0 || palette.size() == 1) {
			return palette.getFirst();
		}
		int id = paletteIndex(data, index, entries);
		return id >= 0 && id < palette.size() ? palette.get(id) : "(bad palette index " + id + ")";
	}

	static int paletteIndex(long[] data, int index, int entries) {
		int perLong = (entries + data.length - 1) / data.length;
		int bits = 64 / perLong;
		long word = data[index / perLong];
		int shift = (index % perLong) * bits;
		return (int) ((word >>> shift) & ((1L << bits) - 1));
	}

	/**
	 * The text of a block state from a palette, such as minecraft:water[level=8]. In 26.x saves an entry is a
	 * block id, or {id, properties}. Older saves use {Name, Properties}.
	 */
	static String stateText(Object state) {
		if (state instanceof Nbt.Compound) {
			String name = nameOf(state);
			if (properties(state) instanceof Nbt.Compound props && !props.isEmpty()) {
				StringBuilder sb = new StringBuilder(name).append('[');
				boolean first = true;
				for (Map.Entry<String, Object> e : props.entrySet()) {
					sb.append(first ? "" : ",").append(e.getKey()).append('=').append(Nbt.plain(e.getValue()));
					first = false;
				}
				return sb.append(']').toString();
			}
			return name;
		}
		return state == null ? "?" : Nbt.plain(state);
	}

	/** Block counts by section, block entities, structures, ticks and the main chunk fields. */
	static JsonObject chunkSummary(Object nbt) {
		JsonObject s = new JsonObject();
		if (!(nbt instanceof Nbt.Compound c)) {
			s.addProperty("note", "The chunk root is not a compound.");
			return s;
		}
		for (String key : List.of("DataVersion", "Status", "xPos", "yPos", "zPos", "LastUpdate", "InhabitedTime",
				"isLightOn")) {
			if (c.containsKey(key)) {
				s.addProperty(key, Nbt.plain(c.get(key)));
			}
		}
		s.add("keys", toArray(c.keySet()));
		JsonArray sectionsOut = new JsonArray();
		List<String> airOnly = new ArrayList<>();
		Map<String, Integer> totals = new TreeMap<>();
		if (c.get("sections") instanceof Nbt.NbtList sections) {
			for (Object o : sections) {
				if (!(o instanceof Nbt.Compound sec) || !(sec.get("block_states") instanceof Nbt.Compound states)) {
					continue;
				}
				String y = Nbt.plain(sec.get("Y"));
				Map<String, Integer> counts = countBlocks(states);
				counts.forEach((k, v) -> totals.merge(k, v, Integer::sum));
				if (counts.size() == 1 && isAir(counts.keySet().iterator().next())) {
					airOnly.add(y);
					continue;
				}
				JsonObject so = new JsonObject();
				so.addProperty("Y", y);
				so.addProperty("blockY", Integer.parseInt(y) * 16 + ".." + (Integer.parseInt(y) * 16 + 15));
				so.add("blocks", countsJson(counts));
				if (sec.get("biomes") instanceof Nbt.Compound biomes && biomes.get("palette") instanceof Nbt.NbtList bp) {
					JsonArray b = new JsonArray();
					bp.forEach(v -> b.add(Nbt.plain(v)));
					so.add("biomes", b);
				}
				sectionsOut.add(so);
			}
		}
		s.addProperty("airOnlySections", String.join(", ", airOnly));
		s.add("sections", sectionsOut);
		s.add("blockTotals", countsJson(totals));
		if (c.get("block_entities") instanceof Nbt.NbtList bes) {
			JsonArray out = new JsonArray();
			for (Object o : bes) {
				if (o instanceof Nbt.Compound b) {
					out.add(Nbt.plain(b.get("id")) + " at " + intOf(b.get("x")) + " " + intOf(b.get("y")) + " "
							+ intOf(b.get("z")) + " (" + b.size() + " keys)");
				}
			}
			s.add("blockEntities", out);
		}
		for (String ticks : List.of("block_ticks", "fluid_ticks")) {
			if (c.get(ticks) instanceof Nbt.NbtList l) {
				s.addProperty(ticks, l.size());
			}
		}
		if (c.get("structures") instanceof Nbt.Compound st) {
			if (st.get("starts") instanceof Nbt.Compound starts) {
				JsonArray a = new JsonArray();
				starts.forEach((k, v) -> {
					if (!(v instanceof Nbt.Compound sc) || !"INVALID".equals(sc.get("id"))) {
						a.add(k);
					}
				});
				s.add("structureStarts", a);
			}
			if (st.get("References") instanceof Nbt.Compound refs) {
				s.add("structureReferences", toArray(refs.keySet()));
			}
		}
		if (c.get("entities") instanceof Nbt.NbtList ents && !ents.isEmpty()) {
			s.addProperty("entitiesInChunk", ents.size() + " (proto chunk; saved entities are in kind=entities)");
		}
		return s;
	}

	static Map<String, Integer> countBlocks(Nbt.Compound states) {
		Map<String, Integer> counts = new LinkedHashMap<>();
		if (!(states.get("palette") instanceof Nbt.NbtList palette) || palette.isEmpty()) {
			return counts;
		}
		if (!(states.get("data") instanceof long[] data) || data.length == 0 || palette.size() == 1) {
			counts.put(nameOf(palette.getFirst()), 4096);
			return counts;
		}
		int[] perId = new int[palette.size()];
		int bad = 0;
		for (int i = 0; i < 4096; i++) {
			int id = paletteIndex(data, i, 4096);
			if (id < perId.length) {
				perId[id]++;
			} else {
				bad++;
			}
		}
		for (int i = 0; i < perId.length; i++) {
			if (perId[i] > 0) {
				counts.merge(nameOf(palette.get(i)), perId[i], Integer::sum);
			}
		}
		if (bad > 0) {
			counts.put("(bad palette index)", bad);
		}
		return counts;
	}

	private static String nameOf(Object state) {
		if (state instanceof Nbt.Compound sc) {
			Object name = sc.containsKey("Name") ? sc.get("Name") : sc.get("id");
			return name instanceof String s ? s : Nbt.plain(state);
		}
		return state == null ? "?" : Nbt.plain(state);
	}

	private static Object properties(Object state) {
		if (state instanceof Nbt.Compound sc) {
			return sc.containsKey("Properties") ? sc.get("Properties") : sc.get("properties");
		}
		return null;
	}

	private static boolean isAir(String name) {
		return name.equals("minecraft:air") || name.equals("minecraft:cave_air") || name.equals("minecraft:void_air");
	}

	private static JsonObject countsJson(Map<String, Integer> counts) {
		JsonObject o = new JsonObject();
		counts.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
				.forEach(e -> o.addProperty(e.getKey(), e.getValue()));
		return o;
	}

	static JsonObject entitiesSummary(Object nbt) {
		JsonObject s = new JsonObject();
		if (!(nbt instanceof Nbt.Compound c)) {
			return s;
		}
		if (c.containsKey("DataVersion")) {
			s.addProperty("DataVersion", Nbt.plain(c.get("DataVersion")));
		}
		Map<String, Integer> counts = new TreeMap<>();
		JsonArray list = new JsonArray();
		if (c.get("Entities") instanceof Nbt.NbtList ents) {
			for (Object o : ents) {
				if (!(o instanceof Nbt.Compound e)) {
					continue;
				}
				String id = Nbt.plain(e.get("id"));
				counts.merge(id, 1, Integer::sum);
				StringBuilder sb = new StringBuilder(id);
				if (e.get("Pos") instanceof Nbt.NbtList pos && pos.size() == 3) {
					sb.append(" at ");
					for (Object p : pos) {
						sb.append(String.format(Locale.ROOT, "%.2f ", ((Number) p).doubleValue()));
					}
					sb.setLength(sb.length() - 1);
				}
				if (e.containsKey("CustomName")) {
					sb.append(", name ").append(Nbt.toSnbt(e.get("CustomName"), Nbt.Limits.COMPACT));
				}
				if (e.get("Passengers") instanceof Nbt.NbtList p) {
					sb.append(", ").append(p.size()).append(" passengers");
				}
				list.add(sb.toString());
			}
		}
		s.add("counts", countsJson(counts));
		s.add("entities", list);
		return s;
	}

	static JsonObject poiSummary(Object nbt) {
		JsonObject s = new JsonObject();
		if (!(nbt instanceof Nbt.Compound c)) {
			return s;
		}
		JsonArray list = new JsonArray();
		if (c.get("Sections") instanceof Nbt.Compound sections) {
			sections.forEach((y, v) -> {
				if (v instanceof Nbt.Compound sec && sec.get("Records") instanceof Nbt.NbtList records) {
					for (Object r : records) {
						if (r instanceof Nbt.Compound rc) {
							String pos = rc.get("pos") instanceof int[] p && p.length == 3
									? p[0] + " " + p[1] + " " + p[2] : Nbt.plain(rc.get("pos"));
							list.add(Nbt.plain(rc.get("type")) + " at " + pos
									+ (rc.containsKey("free_tickets") ? ", free tickets " + Nbt.plain(rc.get("free_tickets")) : ""));
						}
					}
				}
			});
		}
		s.add("pointsOfInterest", list);
		return s;
	}

	// ---------------------------------------------------------------- shared

	/** The NBT at view.nbtPath, or the find hits in it. */
	static String nbtView(Object root, View view) {
		Object value = Nbt.select(root, view.nbtPath());
		StringBuilder sb = new StringBuilder();
		if (view.nbtPath() != null && !view.nbtPath().isBlank()) {
			sb.append("Path: ").append(view.nbtPath()).append(" (").append(Nbt.typeName(value)).append(")\n");
		}
		if (view.find() != null && !view.find().isBlank()) {
			int limit = Math.max(1, view.limits().items() * 4);
			List<Nbt.Hit> hits = Nbt.find(value, view.find(), limit);
			sb.append(hits.size()).append(hits.size() >= limit ? "+" : "").append(" matches for \"")
					.append(view.find()).append("\" (in keys, text and numbers):\n");
			String prefix = view.nbtPath() == null || view.nbtPath().isBlank() ? "" : view.nbtPath();
			for (Nbt.Hit h : hits) {
				String p = prefix.isEmpty() ? h.path() : h.path().startsWith("[") ? prefix + h.path() : prefix + "." + h.path();
				sb.append(p.isEmpty() ? "(root)" : p).append(" = ").append(h.value()).append('\n');
			}
			return sb.toString();
		}
		sb.append(Nbt.toSnbt(value, view.limits()));
		return sb.toString();
	}

	private static String findInJson(JsonElement json, String text, int limit) {
		List<String> hits = new ArrayList<>();
		findInJson(json, "", text.toLowerCase(Locale.ROOT), limit, hits);
		return hits.size() + " matches for \"" + text + "\":\n" + String.join("\n", hits);
	}

	private static void findInJson(JsonElement e, String path, String text, int limit, List<String> hits) {
		if (hits.size() >= limit) {
			return;
		}
		if (e.isJsonObject()) {
			for (Map.Entry<String, JsonElement> m : e.getAsJsonObject().entrySet()) {
				String p = path.isEmpty() ? m.getKey() : path + "." + m.getKey();
				if (m.getKey().toLowerCase(Locale.ROOT).contains(text) && hits.size() < limit) {
					hits.add(p + " = " + cut(m.getValue().toString(), 200));
				} else {
					findInJson(m.getValue(), p, text, limit, hits);
				}
			}
		} else if (e.isJsonArray()) {
			JsonArray a = e.getAsJsonArray();
			for (int i = 0; i < a.size(); i++) {
				findInJson(a.get(i), path + "[" + i + "]", text, limit, hits);
			}
		} else if (e.isJsonPrimitive() && e.getAsString().toLowerCase(Locale.ROOT).contains(text)) {
			hits.add(path + " = " + e);
		}
	}

	/** A world folder: a name in the saves folder, or a full path to a world folder. */
	Path worldDir(String world) throws IOException {
		if (world == null || world.isBlank()) {
			throw new IllegalArgumentException("Give world (a save folder name). Worlds: " + worldNames());
		}
		Path asPath = Path.of(world.trim());
		Path dir = asPath.isAbsolute() ? asPath : savesDir().resolve(world.trim());
		dir = dir.toAbsolutePath().normalize();
		if (!asPath.isAbsolute() && !dir.startsWith(savesDir().toAbsolutePath().normalize())) {
			throw new IllegalArgumentException("world must be a folder name in " + savesDir());
		}
		if (!Files.isDirectory(dir)) {
			throw new IllegalArgumentException("No world '" + world + "' in " + savesDir() + ". Worlds: " + worldNames());
		}
		return dir;
	}

	private String worldNames() throws IOException {
		if (!Files.isDirectory(savesDir())) {
			return "(none, no saves folder)";
		}
		try (Stream<Path> s = Files.list(savesDir())) {
			List<String> names = s.filter(Files::isDirectory).map(p -> p.getFileName().toString()).sorted().toList();
			return names.isEmpty() ? "(none)" : String.join(", ", names);
		}
	}

	/** A path in the world folder. Paths that go out of the world folder are not allowed. */
	static Path inside(Path root, String path) {
		Path p = root.resolve(path.trim().replace('\\', '/')).toAbsolutePath().normalize();
		if (!p.startsWith(root.toAbsolutePath().normalize())) {
			throw new IllegalArgumentException("path must be in the world folder: " + path);
		}
		return p;
	}

	private static String rel(Path root, Path p) {
		return root.relativize(p).toString().replace('\\', '/');
	}

	static String extension(Path p) {
		String n = p.getFileName().toString();
		if (n.endsWith(".dat_old")) {
			return ".dat_old";
		}
		int dot = n.lastIndexOf('.');
		return dot < 0 ? "" : n.substring(dot).toLowerCase(Locale.ROOT);
	}

	private static Instant modified(Path p) {
		try {
			return Files.getLastModifiedTime(p).toInstant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
		} catch (IOException e) {
			return Instant.EPOCH;
		}
	}

	static String size(long bytes) {
		if (bytes < 1024) {
			return bytes + " B";
		}
		if (bytes < 1024 * 1024) {
			return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
		}
		return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024));
	}

	static String cut(String s, int maxChars) {
		if (maxChars <= 0 || s.length() <= maxChars) {
			return s;
		}
		return s.substring(0, maxChars) + "\n... (cut at " + maxChars + " of " + s.length()
				+ " characters; use nbt_path, find, max_depth or max_chars)";
	}

	private static String hex(byte[] bytes, int n) {
		return HexFormat.ofDelimiter(" ").formatHex(bytes, 0, Math.min(n, bytes.length));
	}

	private static int readInt(byte[] b, int at) {
		return ((b[at] & 0xFF) << 24) | ((b[at + 1] & 0xFF) << 16) | ((b[at + 2] & 0xFF) << 8) | (b[at + 3] & 0xFF);
	}

	private static int intOf(Object v) {
		return v instanceof Number n ? n.intValue() : Integer.MIN_VALUE;
	}

	private static void addIfPresent(JsonObject o, String name, Nbt.Compound c, String key) {
		Object v = c.get(key);
		if (v != null) {
			o.addProperty(name, Nbt.plain(v));
		}
	}

	private static JsonArray toArray(Iterable<String> values) {
		JsonArray a = new JsonArray();
		values.forEach(a::add);
		return a;
	}
}
