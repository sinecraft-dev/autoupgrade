package dev.sinecraft.autoupgrade.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class ModCompatibility {
	private static final long MAX_METADATA_BYTES = 2L * 1024 * 1024;

	private ModCompatibility() {
	}

	public record Result(boolean compatible, String modId, String version, String reasonKey, String detail) {
		public static Result compatible(String modId, String version) {
			return new Result(true, modId, version, null, null);
		}

		public static Result incompatible(String modId, String version, String reasonKey, String detail) {
			return new Result(false, modId, version, reasonKey, detail);
		}
	}

	public record ModMetadata(String modId, String version) {
	}

	private record ConstraintOutcome(boolean ok, String failureKey, String detail) {
		static ConstraintOutcome success() {
			return new ConstraintOutcome(true, null, null);
		}

		static ConstraintOutcome failure(String key, String detail) {
			return new ConstraintOutcome(false, key, detail);
		}
	}

	public static Result inspectJar(Path jar, GameContext context) {
		if (jar == null || !java.nio.file.Files.isRegularFile(jar)) {
			return Result.incompatible(null, null, "local.reason.metadata_missing", "file not found");
		}
		try (ZipFile zip = new ZipFile(jar.toFile())) {
			ZipEntry fabricEntry = zip.getEntry("fabric.mod.json");
			if (fabricEntry != null) {
				String json = readEntry(zip, fabricEntry);
				if (json == null) {
					return Result.incompatible(null, null, "local.reason.metadata_corrupt", "fabric.mod.json is too large");
				}
				try {
					JsonElement parsed = JsonParser.parseString(json);
					if (!parsed.isJsonObject()) {
						return Result.incompatible(null, null, "local.reason.metadata_corrupt", "fabric.mod.json is not an object");
					}
					return evaluateFabric(parsed.getAsJsonObject(), context);
				} catch (RuntimeException e) {
					return Result.incompatible(null, null, "local.reason.metadata_corrupt", "fabric.mod.json: " + brief(e.getMessage()));
				}
			}
			ZipEntry quiltEntry = zip.getEntry("quilt.mod.json");
			if (quiltEntry != null) {
				String json = readEntry(zip, quiltEntry);
				if (json == null) {
					return Result.incompatible(null, null, "local.reason.metadata_corrupt", "quilt.mod.json is too large");
				}
				try {
					JsonElement parsed = JsonParser.parseString(json);
					if (!parsed.isJsonObject()) {
						return Result.incompatible(null, null, "local.reason.metadata_corrupt", "quilt.mod.json is not an object");
					}
					return evaluateQuilt(parsed.getAsJsonObject(), context);
				} catch (RuntimeException e) {
					return Result.incompatible(null, null, "local.reason.metadata_corrupt", "quilt.mod.json: " + brief(e.getMessage()));
				}
			}
			return Result.incompatible(null, null, "local.reason.metadata_missing", "neither fabric.mod.json nor quilt.mod.json is present");
		} catch (IOException e) {
			return Result.incompatible(null, null, "local.reason.metadata_corrupt", "unreadable jar: " + brief(e.getMessage()));
		}
	}

	private static String readEntry(ZipFile zip, ZipEntry entry) throws IOException {
		if (entry.getSize() > MAX_METADATA_BYTES) {
			return null;
		}
		try (InputStream in = zip.getInputStream(entry)) {
			byte[] bytes = IoUtils.readAllBytesLimited(in, MAX_METADATA_BYTES);
			return new String(bytes, StandardCharsets.UTF_8);
		}
	}

	public static Optional<String> readModIdLenient(Path jar) {
		return readModMetadataLenient(jar).map(ModMetadata::modId);
	}

	public static Optional<ModMetadata> readModMetadataLenient(Path jar) {
		if (jar == null || !java.nio.file.Files.isRegularFile(jar)) {
			return Optional.empty();
		}
		try (ZipFile zip = new ZipFile(jar.toFile())) {
			ZipEntry fabricEntry = zip.getEntry("fabric.mod.json");
			if (fabricEntry != null) {
				String json = readEntry(zip, fabricEntry);
				if (json != null) {
					JsonElement parsed = JsonParser.parseString(json);
					if (parsed.isJsonObject()) {
						JsonObject root = parsed.getAsJsonObject();
						String id = optionalNonBlank(root, "id");
						if (id != null) {
							return Optional.of(new ModMetadata(id, optionalNonBlank(root, "version")));
						}
					}
				}
			}
			ZipEntry quiltEntry = zip.getEntry("quilt.mod.json");
			if (quiltEntry != null) {
				String json = readEntry(zip, quiltEntry);
				if (json != null) {
					JsonElement parsed = JsonParser.parseString(json);
					if (parsed.isJsonObject()) {
						JsonElement loader = parsed.getAsJsonObject().get("quilt_loader");
						if (loader != null && loader.isJsonObject()) {
							JsonObject quiltLoader = loader.getAsJsonObject();
							String id = optionalNonBlank(quiltLoader, "id");
							if (id != null) {
								return Optional.of(new ModMetadata(id, optionalNonBlank(quiltLoader, "version")));
							}
						}
					}
				}
			}
		} catch (IOException | RuntimeException ignored) {
		}
		return Optional.empty();
	}

	private static String optionalNonBlank(JsonObject object, String key) {
		String value = optionalString(object, key);
		return value == null || value.isBlank() ? null : value;
	}

	public static Result evaluateFabric(JsonObject root, GameContext context) {
		String id = optionalString(root, "id");
		String version = optionalString(root, "version");
		if (id == null || id.isBlank()) {
			return Result.incompatible(null, version, "local.reason.metadata_invalid", "missing mod id");
		}
		JsonElement dependsElement = root.get("depends");
		if (dependsElement == null || !dependsElement.isJsonObject()) {
			return Result.incompatible(id, version, "local.reason.missing_constraint", "depends");
		}
		JsonObject depends = dependsElement.getAsJsonObject();
		ConstraintOutcome minecraft = checkConstraint(depends, "minecraft", context.minecraftVersion(), "local.reason.mc_constraint");
		if (!minecraft.ok()) {
			return Result.incompatible(id, version, minecraft.failureKey(), minecraft.detail());
		}
		ConstraintOutcome loader = checkConstraint(depends, "fabricloader", context.loaderVersion(), "local.reason.loader_constraint");
		if (!loader.ok()) {
			return Result.incompatible(id, version, loader.failureKey(), loader.detail());
		}
		ConstraintOutcome java = checkConstraint(depends, "java", context.javaVersion(), "local.reason.java_constraint");
		if (!java.ok()) {
			return Result.incompatible(id, version, java.failureKey(), java.detail());
		}
		return Result.compatible(id, version);
	}

	public static Result evaluateQuilt(JsonObject root, GameContext context) {
		JsonElement loaderElement = root.get("quilt_loader");
		if (loaderElement == null || !loaderElement.isJsonObject()) {
			return Result.incompatible(null, null, "local.reason.metadata_invalid", "missing quilt_loader");
		}
		JsonObject loader = loaderElement.getAsJsonObject();
		String id = optionalString(loader, "id");
		String version = optionalString(loader, "version");
		if (id == null || id.isBlank()) {
			return Result.incompatible(null, version, "local.reason.metadata_invalid", "missing mod id");
		}
		JsonElement dependsElement = loader.get("depends");
		if (dependsElement == null || !dependsElement.isJsonArray()) {
			return Result.incompatible(id, version, "local.reason.missing_constraint", "quilt_loader.depends");
		}
		JsonArray depends = dependsElement.getAsJsonArray();
		ConstraintOutcome minecraft = checkQuiltConstraint(depends, "minecraft", context.minecraftVersion(), "local.reason.mc_constraint");
		if (!minecraft.ok()) {
			return Result.incompatible(id, version, minecraft.failureKey(), minecraft.detail());
		}
		String loaderKey = hasQuiltDependency(depends, "fabricloader") ? "fabricloader" : "quilt_loader";
		ConstraintOutcome loaderOutcome = checkQuiltConstraint(depends, loaderKey, context.loaderVersion(), "local.reason.loader_constraint");
		if (!loaderOutcome.ok()) {
			return Result.incompatible(id, version, loaderOutcome.failureKey(), loaderOutcome.detail());
		}
		ConstraintOutcome java = checkQuiltConstraint(depends, "java", context.javaVersion(), "local.reason.java_constraint");
		if (!java.ok()) {
			return Result.incompatible(id, version, java.failureKey(), java.detail());
		}
		return Result.compatible(id, version);
	}

	private static ConstraintOutcome checkConstraint(JsonObject depends, String key, String current, String mismatchKey) {
		JsonElement element = depends.get(key);
		if (element == null || element.isJsonNull()) {
			return ConstraintOutcome.failure("local.reason.missing_constraint", "depends." + key);
		}
		VersionPredicate predicate;
		try {
			predicate = VersionPredicate.parse(element);
		} catch (RuntimeException e) {
			return ConstraintOutcome.failure("local.reason.invalid_constraint", "depends." + key + ": " + brief(e.getMessage()));
		}
		boolean matches;
		try {
			matches = predicate.matches(current);
		} catch (RuntimeException e) {
			return ConstraintOutcome.failure("local.reason.invalid_constraint", "depends." + key + ": " + brief(e.getMessage()));
		}
		if (!matches) {
			return ConstraintOutcome.failure(mismatchKey, "requires " + condense(element) + "; current " + current);
		}
		return ConstraintOutcome.success();
	}

	private static ConstraintOutcome checkQuiltConstraint(JsonArray depends, String key, String current, String mismatchKey) {
		JsonObject entry = findQuiltDependency(depends, key);
		if (entry == null) {
			return ConstraintOutcome.failure("local.reason.missing_constraint", "quilt_loader.depends[" + key + "]");
		}
		VersionPredicate predicate;
		try {
			JsonElement versions = entry.get("versions");
			predicate = versions == null || versions.isJsonNull() ? VersionPredicate.any() : VersionPredicate.parse(versions);
		} catch (RuntimeException e) {
			return ConstraintOutcome.failure("local.reason.invalid_constraint", "quilt_loader.depends[" + key + "]: " + brief(e.getMessage()));
		}
		boolean matches;
		try {
			matches = predicate.matches(current);
		} catch (RuntimeException e) {
			return ConstraintOutcome.failure("local.reason.invalid_constraint", "quilt_loader.depends[" + key + "]: " + brief(e.getMessage()));
		}
		if (!matches) {
			return ConstraintOutcome.failure(mismatchKey, "requires " + condense(entry.get("versions")) + "; current " + current);
		}
		return ConstraintOutcome.success();
	}

	private static boolean hasQuiltDependency(JsonArray depends, String key) {
		return findQuiltDependency(depends, key) != null;
	}

	private static JsonObject findQuiltDependency(JsonArray depends, String key) {
		for (JsonElement element : depends) {
			if (!element.isJsonObject()) {
				continue;
			}
			JsonObject object = element.getAsJsonObject();
			String id = optionalString(object, "id");
			if (id != null && id.toLowerCase(Locale.ROOT).equals(key)) {
				return object;
			}
		}
		return null;
	}

	private static String condense(JsonElement element) {
		if (element == null) {
			return "*";
		}
		if (element.isJsonArray()) {
			StringBuilder builder = new StringBuilder("[");
			JsonArray array = element.getAsJsonArray();
			for (int i = 0; i < array.size(); i++) {
				if (i > 0) {
					builder.append(" | ");
				}
				builder.append(condense(array.get(i)));
			}
			return builder.append(']').toString();
		}
		if (element.isJsonPrimitive()) {
			return element.getAsString();
		}
		return element.toString();
	}

	private static String optionalString(JsonObject object, String key) {
		JsonElement element = object.get(key);
		if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
			return null;
		}
		return element.getAsString();
	}

	private static String brief(String message) {
		if (message == null) {
			return "invalid metadata";
		}
		String compact = message.replaceAll("[\\r\\n]+", " ").trim();
		return compact.length() > 160 ? compact.substring(0, 160) + "..." : compact;
	}
}
