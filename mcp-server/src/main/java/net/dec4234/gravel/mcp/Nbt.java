package net.dec4234.gravel.mcp;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * Reads Minecraft NBT (Named Binary Tag) data with no game code, and writes it as SNBT text.
 *
 * <p>Values are plain Java objects: Byte, Short, Integer, Long, Float, Double, String, byte[], int[], long[],
 * {@link Compound} (a map) and {@link NbtList}.
 */
final class Nbt {
	private static final int MAX_NESTING = 512;
	private static final Pattern PLAIN_KEY = Pattern.compile("[A-Za-z0-9._+-]+");

	private Nbt() {
	}

	/** A compound tag. The key order is the order in the file. */
	static final class Compound extends LinkedHashMap<String, Object> {
	}

	/** A list tag. elementType is the tag id of the elements (0 for an empty list). */
	static final class NbtList extends ArrayList<Object> {
		final int elementType;

		NbtList(int elementType) {
			this.elementType = elementType;
		}
	}

	/** A root tag and its name (an empty name in most files). */
	record Root(String name, Object value) {
	}

	// ---------------------------------------------------------------- read

	/** Reads a file that is gzip, zlib or not compressed (found from the first bytes). */
	static Root read(byte[] bytes) throws IOException {
		return readUncompressed(decompress(bytes));
	}

	/** Undoes gzip or zlib compression if the bytes start with its header. Other bytes come back as they are. */
	static byte[] decompress(byte[] bytes) throws IOException {
		if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0x1F && (bytes[1] & 0xFF) == 0x8B) {
			try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
				return in.readAllBytes();
			}
		}
		if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0x78 && ((bytes[0] & 0xFF) * 256 + (bytes[1] & 0xFF)) % 31 == 0) {
			try (InputStream in = new InflaterInputStream(new ByteArrayInputStream(bytes))) {
				return in.readAllBytes();
			}
		}
		return bytes;
	}

	static Root readUncompressed(byte[] bytes) throws IOException {
		DataInputStream in = new DataInputStream(new BufferedInputStream(new ByteArrayInputStream(bytes)));
		int type = in.readUnsignedByte();
		if (type == 0) {
			return new Root("", new Compound());
		}
		if (type > 12) {
			throw new IOException("Not NBT data: the first byte is " + type + ", not a tag type (1-12).");
		}
		String name = in.readUTF();
		return new Root(name, readPayload(in, type, 0));
	}

	private static Object readPayload(DataInput in, int type, int depth) throws IOException {
		if (depth > MAX_NESTING) {
			throw new IOException("NBT is nested more than " + MAX_NESTING + " levels.");
		}
		return switch (type) {
			case 1 -> in.readByte();
			case 2 -> in.readShort();
			case 3 -> in.readInt();
			case 4 -> in.readLong();
			case 5 -> in.readFloat();
			case 6 -> in.readDouble();
			case 7 -> {
				byte[] a = new byte[length(in)];
				in.readFully(a);
				yield a;
			}
			case 8 -> in.readUTF();
			case 9 -> {
				int elementType = in.readUnsignedByte();
				int n = in.readInt();
				NbtList list = new NbtList(n <= 0 ? 0 : elementType);
				for (int i = 0; i < n; i++) {
					list.add(unwrap(readPayload(in, elementType, depth + 1)));
				}
				yield list;
			}
			case 10 -> {
				Compound c = new Compound();
				while (true) {
					int t = in.readUnsignedByte();
					if (t == 0) {
						break;
					}
					String key = in.readUTF();
					c.put(key, readPayload(in, t, depth + 1));
				}
				yield c;
			}
			case 11 -> {
				int[] a = new int[length(in)];
				for (int i = 0; i < a.length; i++) {
					a[i] = in.readInt();
				}
				yield a;
			}
			case 12 -> {
				long[] a = new long[length(in)];
				for (int i = 0; i < a.length; i++) {
					a[i] = in.readLong();
				}
				yield a;
			}
			default -> throw new IOException("Unknown NBT tag type " + type);
		};
	}

	/**
	 * A list with mixed element types (allowed since 1.21.5) is saved as a list of compounds, and each element
	 * that is not a compound is wrapped in a compound with one empty key. This gives back the element.
	 */
	private static Object unwrap(Object element) {
		if (element instanceof Compound c && c.size() == 1 && c.containsKey("")) {
			return c.get("");
		}
		return element;
	}

	private static int length(DataInput in) throws IOException {
		int n = in.readInt();
		if (n < 0 || n > 64 * 1024 * 1024) {
			throw new IOException("Bad NBT array length " + n);
		}
		return n;
	}

	// ---------------------------------------------------------------- path

	/**
	 * Gets the value at a path such as {@code Data.Player.Inventory[0].id}. Parts: a key (in double quotes if it
	 * has dots or brackets, as in {@code "minecraft:foo"}), {@code [n]} for a list or array index (negative counts
	 * from the end), and {@code [key=value]} for the first list element whose key has that value, such as
	 * {@code sections[Y=4]} or {@code block_entities[id=minecraft:chest]}.
	 */
	static Object select(Object root, String path) {
		if (path == null || path.isBlank()) {
			return root;
		}
		Object cur = root;
		StringBuilder at = new StringBuilder();
		for (String part : splitPath(path)) {
			cur = step(cur, part, at.isEmpty() ? "(root)" : at.toString());
			if (!part.startsWith("[") && !at.isEmpty()) {
				at.append('.');
			}
			at.append(part);
		}
		return cur;
	}

	static List<String> splitPath(String path) {
		List<String> parts = new ArrayList<>();
		int i = 0;
		int n = path.length();
		while (i < n) {
			char c = path.charAt(i);
			if (c == '.') {
				i++;
			} else if (c == '[') {
				int end = path.indexOf(']', i);
				if (end < 0) {
					throw new IllegalArgumentException("nbt_path has a '[' with no ']': " + path);
				}
				parts.add(path.substring(i, end + 1));
				i = end + 1;
			} else if (c == '"') {
				int end = path.indexOf('"', i + 1);
				if (end < 0) {
					throw new IllegalArgumentException("nbt_path has a '\"' with no end: " + path);
				}
				parts.add(path.substring(i + 1, end));
				i = end + 1;
			} else {
				int end = i;
				while (end < n && path.charAt(end) != '.' && path.charAt(end) != '[') {
					end++;
				}
				parts.add(path.substring(i, end));
				i = end;
			}
		}
		return parts;
	}

	private static Object step(Object cur, String part, String at) {
		if (part.startsWith("[")) {
			String inner = part.substring(1, part.length() - 1).trim();
			int eq = inner.indexOf('=');
			if (eq > 0) {
				if (!(cur instanceof NbtList list)) {
					throw new IllegalArgumentException(at + " is not a list, so " + part + " does not work.");
				}
				String key = inner.substring(0, eq).trim();
				String want = inner.substring(eq + 1).trim();
				for (Object e : list) {
					if (e instanceof Compound c && c.containsKey(key) && plain(c.get(key)).equals(want)) {
						return e;
					}
				}
				throw new IllegalArgumentException("No element of " + at + " has " + key + "=" + want + ".");
			}
			int index;
			try {
				index = Integer.parseInt(inner);
			} catch (NumberFormatException e) {
				throw new IllegalArgumentException("Bad index " + part + " in nbt_path.");
			}
			int size = sizeOf(cur);
			if (size < 0) {
				throw new IllegalArgumentException(at + " is not a list or array, so " + part + " does not work.");
			}
			if (index < 0) {
				index += size;
			}
			if (index < 0 || index >= size) {
				throw new IllegalArgumentException("Index " + part + " is out of range: " + at + " has " + size + " elements.");
			}
			return switch (cur) {
				case NbtList l -> l.get(index);
				case byte[] a -> a[index];
				case int[] a -> a[index];
				case long[] a -> a[index];
				default -> throw new IllegalStateException();
			};
		}
		if (!(cur instanceof Compound c)) {
			throw new IllegalArgumentException(at + " is not a compound, so it has no key '" + part + "'.");
		}
		if (!c.containsKey(part)) {
			throw new IllegalArgumentException(at + " has no key '" + part + "'. Keys: " + String.join(", ", c.keySet()));
		}
		return c.get(part);
	}

	private static int sizeOf(Object v) {
		return switch (v) {
			case NbtList l -> l.size();
			case byte[] a -> a.length;
			case int[] a -> a.length;
			case long[] a -> a.length;
			default -> -1;
		};
	}

	/** A value as plain text with no type suffix, for matching: 4b gives "4", a string gives its text. */
	static String plain(Object v) {
		return v instanceof Number || v instanceof String ? String.valueOf(v) : toSnbt(v, Limits.COMPACT);
	}

	// ---------------------------------------------------------------- find

	/** A key or value that matches a find text, with its full path. */
	record Hit(String path, String value) {
	}

	/** Finds keys and simple values (numbers, strings) that have the text, ignoring case. */
	static List<Hit> find(Object root, String text, int limit) {
		List<Hit> hits = new ArrayList<>();
		find(root, "", text.toLowerCase(Locale.ROOT), limit, hits);
		return hits;
	}

	private static void find(Object v, String path, String text, int limit, List<Hit> hits) {
		if (hits.size() >= limit) {
			return;
		}
		switch (v) {
			case Compound c -> {
				for (Map.Entry<String, Object> e : c.entrySet()) {
					String p = path.isEmpty() ? keyText(e.getKey()) : path + "." + keyText(e.getKey());
					Object child = e.getValue();
					boolean container = child instanceof Compound || child instanceof NbtList;
					if (e.getKey().toLowerCase(Locale.ROOT).contains(text)) {
						hits.add(new Hit(p, toSnbt(child, Limits.COMPACT)));
						if (hits.size() >= limit) {
							return;
						}
						if (!container) {
							continue;
						}
					}
					find(child, p, text, limit, hits);
				}
			}
			case NbtList l -> {
				for (int i = 0; i < l.size(); i++) {
					find(l.get(i), path + "[" + i + "]", text, limit, hits);
				}
			}
			case String s -> {
				if (s.toLowerCase(Locale.ROOT).contains(text)) {
					hits.add(new Hit(path, toSnbt(s, Limits.COMPACT)));
				}
			}
			case Number n -> {
				if (String.valueOf(n).equals(text)) {
					hits.add(new Hit(path, toSnbt(n, Limits.COMPACT)));
				}
			}
			default -> {
			}
		}
	}

	// ---------------------------------------------------------------- SNBT

	/**
	 * How much of a value to write. depth: compounds and lists deeper than this show only their size. items: list
	 * elements shown. arrayItems: byte, int and long array elements shown. indent: pretty print with line breaks.
	 */
	record Limits(int depth, int items, int arrayItems, boolean indent) {
		static final Limits COMPACT = new Limits(2, 8, 8, false);
	}

	static String toSnbt(Object v, Limits limits) {
		StringBuilder sb = new StringBuilder();
		write(sb, v, limits, 0);
		return sb.toString();
	}

	private static void write(StringBuilder sb, Object v, Limits lim, int depth) {
		switch (v) {
			case Byte b -> sb.append(b).append('b');
			case Short s -> sb.append(s).append('s');
			case Integer i -> sb.append(i);
			case Long l -> sb.append(l).append('L');
			case Float f -> sb.append(f).append('f');
			case Double d -> sb.append(d).append('d');
			case String s -> sb.append(quote(s));
			case byte[] a -> writeArray(sb, 'B', a.length, lim, i -> a[i] + "b");
			case int[] a -> writeArray(sb, 'I', a.length, lim, i -> String.valueOf(a[i]));
			case long[] a -> writeArray(sb, 'L', a.length, lim, i -> a[i] + "L");
			case Compound c -> {
				if (c.isEmpty()) {
					sb.append("{}");
				} else if (depth >= lim.depth()) {
					sb.append("{...").append(c.size()).append(c.size() == 1 ? " key}" : " keys}");
				} else {
					sb.append('{');
					boolean first = true;
					for (Map.Entry<String, Object> e : c.entrySet()) {
						if (!first) {
							sb.append(',');
						}
						first = false;
						newline(sb, lim, depth + 1);
						sb.append(keyText(e.getKey())).append(": ");
						write(sb, e.getValue(), lim, depth + 1);
					}
					newline(sb, lim, depth);
					sb.append('}');
				}
			}
			case NbtList l -> {
				if (l.isEmpty()) {
					sb.append("[]");
				} else if (depth >= lim.depth()) {
					sb.append("[...").append(l.size()).append(l.size() == 1 ? " element]" : " elements]");
				} else {
					boolean simple = l.elementType != 9 && l.elementType != 10;
					boolean breakLines = lim.indent() && !simple;
					sb.append('[');
					int shown = Math.min(l.size(), Math.max(0, lim.items()));
					for (int i = 0; i < shown; i++) {
						if (i > 0) {
							sb.append(breakLines ? "," : ", ");
						}
						if (breakLines) {
							newline(sb, lim, depth + 1);
						}
						write(sb, l.get(i), lim, depth + 1);
					}
					if (shown < l.size()) {
						if (shown > 0) {
							sb.append(breakLines ? "," : ", ");
						}
						if (breakLines) {
							newline(sb, lim, depth + 1);
						}
						sb.append("... ").append(l.size() - shown).append(" more");
					}
					if (breakLines) {
						newline(sb, lim, depth);
					}
					sb.append(']');
				}
			}
			default -> sb.append(v);
		}
	}

	private static void writeArray(StringBuilder sb, char type, int length, Limits lim,
			java.util.function.IntFunction<String> element) {
		sb.append('[').append(type).append(';');
		int shown = Math.min(length, Math.max(0, lim.arrayItems()));
		for (int i = 0; i < shown; i++) {
			sb.append(i == 0 ? " " : ", ").append(element.apply(i));
		}
		if (shown < length) {
			sb.append(shown == 0 ? " " : ", ").append("... ").append(length - shown).append(" more");
		}
		sb.append(']');
	}

	private static void newline(StringBuilder sb, Limits lim, int depth) {
		if (lim.indent()) {
			sb.append('\n').append("  ".repeat(depth));
		}
	}

	static String keyText(String key) {
		return PLAIN_KEY.matcher(key).matches() ? key : quote(key);
	}

	static String quote(String s) {
		StringBuilder sb = new StringBuilder(s.length() + 2).append('"');
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			switch (c) {
				case '"' -> sb.append("\\\"");
				case '\\' -> sb.append("\\\\");
				case '\n' -> sb.append("\\n");
				case '\t' -> sb.append("\\t");
				default -> sb.append(c);
			}
		}
		return sb.append('"').toString();
	}

	/** The tag type name of a value, such as compound or long_array. */
	static String typeName(Object v) {
		return switch (v) {
			case Byte b -> "byte";
			case Short s -> "short";
			case Integer i -> "int";
			case Long l -> "long";
			case Float f -> "float";
			case Double d -> "double";
			case String s -> "string";
			case byte[] a -> "byte_array";
			case int[] a -> "int_array";
			case long[] a -> "long_array";
			case Compound c -> "compound";
			case NbtList l -> "list";
			default -> v.getClass().getSimpleName();
		};
	}
}
