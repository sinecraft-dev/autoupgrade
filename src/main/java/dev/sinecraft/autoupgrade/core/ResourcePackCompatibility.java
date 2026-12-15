package dev.sinecraft.autoupgrade.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class ResourcePackCompatibility {
	private static final long MAX_PACK_META_BYTES = 1024L * 1024;

	private ResourcePackCompatibility() {
	}

	public enum State {
		COMPATIBLE,
		INCOMPATIBLE,
		UNVERIFIABLE
	}

	public record Result(State state, String detail) {
		public boolean compatible() {
			return state == State.COMPATIBLE;
		}

		static Result compatible(String detail) {
			return new Result(State.COMPATIBLE, detail);
		}

		static Result incompatible(String detail) {
			return new Result(State.INCOMPATIBLE, detail);
		}

		static Result unverifiable(String detail) {
			return new Result(State.UNVERIFIABLE, detail);
		}
	}

	private record PackVersion(int major, int minor) implements Comparable<PackVersion> {
		@Override
		public int compareTo(PackVersion other) {
			int majorCompare = Integer.compare(major, other.major);
			return majorCompare != 0 ? majorCompare : Integer.compare(minor, other.minor);
		}

		@Override
		public String toString() {
			return major + "." + minor;
		}
	}

	public static Result inspect(Path packPath, GameContext context) {
		if (packPath == null || !Files.exists(packPath)) {
			return Result.unverifiable("pack not found");
		}
		String json;
		try {
			if (Files.isDirectory(packPath)) {
				Path meta = packPath.resolve("pack.mcmeta");
				if (!Files.isRegularFile(meta) || Files.isSymbolicLink(meta)) {
					return Result.unverifiable("pack.mcmeta is missing");
				}
				if (Files.size(meta) > MAX_PACK_META_BYTES) {
					return Result.unverifiable("pack.mcmeta is too large");
				}
				json = Files.readString(meta, StandardCharsets.UTF_8);
			} else {
				try (ZipFile zip = new ZipFile(packPath.toFile())) {
					ZipEntry entry = zip.getEntry("pack.mcmeta");
					if (entry == null) {
						return Result.unverifiable("pack.mcmeta is missing");
					}
					if (entry.getSize() > MAX_PACK_META_BYTES) {
						return Result.unverifiable("pack.mcmeta is too large");
					}
					try (InputStream in = zip.getInputStream(entry)) {
						json = new String(IoUtils.readAllBytesLimited(in, MAX_PACK_META_BYTES), StandardCharsets.UTF_8);
					}
				}
			}
		} catch (IOException | RuntimeException e) {
			return Result.unverifiable("unreadable pack.mcmeta");
		}
		try {
			JsonElement root = JsonParser.parseString(json);
			if (root == null || !root.isJsonObject()) {
				return Result.unverifiable("pack.mcmeta is not an object");
			}
			return evaluate(root.getAsJsonObject(), context.resourcePackFormatMajor(), context.resourcePackFormatMinor());
		} catch (RuntimeException e) {
			return Result.unverifiable("invalid pack.mcmeta");
		}
	}

	public static Result evaluate(JsonObject root, int currentMajor, int currentMinor) {
		JsonElement packElement = root.get("pack");
		if (packElement == null || !packElement.isJsonObject()) {
			return Result.unverifiable("missing pack section");
		}
		JsonObject pack = packElement.getAsJsonObject();
		PackVersion current = new PackVersion(currentMajor, currentMinor);

		boolean hasMin = pack.has("min_format");
		boolean hasMax = pack.has("max_format");
		if (hasMin || hasMax) {
			if (!hasMin || !hasMax) {
				return Result.unverifiable("both min_format and max_format are required");
			}
			PackVersion min = parsePackVersion(pack.get("min_format"));
			PackVersion max = parsePackVersion(pack.get("max_format"));
			if (min == null || max == null || min.compareTo(max) > 0) {
				return Result.unverifiable("invalid min_format/max_format");
			}
			String detail = "range " + min + ".." + max + ", current " + current;
			return current.compareTo(min) >= 0 && current.compareTo(max) <= 0
				? Result.compatible(detail)
				: Result.incompatible(detail);
		}

		Integer packFormat = parseSingleFormat(pack.get("pack_format"));
		JsonElement supported = pack.get("supported_formats");
		if (supported != null && !supported.isJsonNull()) {
			int[] range = parseRange(supported);
			if (range == null || range[0] > range[1]) {
				return Result.unverifiable("invalid supported_formats");
			}
			String detail = "supported_formats " + range[0] + ".." + range[1] + ", current " + currentMajor;
			return currentMajor >= range[0] && currentMajor <= range[1]
				? Result.compatible(detail)
				: Result.incompatible(detail);
		}
		if (packFormat == null) {
			return Result.unverifiable("missing pack_format");
		}
		String detail = "pack_format " + packFormat + ", current " + currentMajor;
		return packFormat == currentMajor ? Result.compatible(detail) : Result.incompatible(detail);
	}

	private static Integer parseSingleFormat(JsonElement element) {
		if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
			return null;
		}
		try {
			double number = element.getAsDouble();
			if (number != Math.rint(number) || number < 0 || number > Integer.MAX_VALUE) {
				return null;
			}
			return (int) number;
		} catch (RuntimeException e) {
			return null;
		}
	}

	private static int[] parseRange(JsonElement element) {
		if (element.isJsonObject()) {
			JsonObject object = element.getAsJsonObject();
			Integer min = parseSingleFormat(object.get("min_inclusive"));
			Integer max = parseSingleFormat(object.get("max_inclusive"));
			return min == null || max == null ? null : new int[]{min, max};
		}
		if (element.isJsonArray()) {
			JsonArray array = element.getAsJsonArray();
			if (array.size() != 2) {
				return null;
			}
			Integer min = parseSingleFormat(array.get(0));
			Integer max = parseSingleFormat(array.get(1));
			return min == null || max == null ? null : new int[]{min, max};
		}
		Integer single = parseSingleFormat(element);
		return single == null ? null : new int[]{single, single};
	}

	private static PackVersion parsePackVersion(JsonElement element) {
		if (element == null || element.isJsonNull()) {
			return null;
		}
		if (element.isJsonPrimitive()) {
			if (element.getAsJsonPrimitive().isNumber()) {
				Integer major = parseSingleFormat(element);
				return major == null ? null : new PackVersion(major, 0);
			}
			if (element.getAsJsonPrimitive().isString()) {
				String raw = element.getAsString().trim().toLowerCase(Locale.ROOT);
				String[] parts = raw.split("\\.", -1);
				if (parts.length < 1 || parts.length > 2) {
					return null;
				}
				try {
					int major = Integer.parseInt(parts[0]);
					int minor = parts.length == 2 ? Integer.parseInt(parts[1]) : 0;
					return major < 0 || minor < 0 ? null : new PackVersion(major, minor);
				} catch (NumberFormatException e) {
					return null;
				}
			}
			return null;
		}
		if (element.isJsonArray()) {
			JsonArray array = element.getAsJsonArray();
			if (array.size() < 1 || array.size() > 2) {
				return null;
			}
			Integer major = parseSingleFormat(array.get(0));
			Integer minor = array.size() == 2 ? parseSingleFormat(array.get(1)) : Integer.valueOf(0);
			return major == null || minor == null ? null : new PackVersion(major, minor);
		}
		if (element.isJsonObject()) {
			JsonObject object = element.getAsJsonObject();
			Integer major = parseSingleFormat(object.has("major") ? object.get("major") : object.get("major_version"));
			Integer minor = parseSingleFormat(object.has("minor") ? object.get("minor") : object.get("minor_version"));
			if (minor == null) {
				minor = 0;
			}
			return major == null || minor == null ? null : new PackVersion(major, minor);
		}
		return null;
	}
}
