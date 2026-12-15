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
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

public final class ModCompatibility {
	private static final long MAX_METADATA_BYTES = 2L * 1024 * 1024;
	private static final long MAX_NESTED_METADATA_BYTES = 512L * 1024;
	private static final Set<String> PLATFORM_DEPENDENCIES = Set.of(
		"minecraft", "fabricloader", "fabric-loader", "java", "quilt_loader",
		"forge", "neoforge", "javafml", "lowcodefml", "fml", "mixinextras"
	);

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
		String loader = context == null ? AutoUpgradeConstants.LOADER : GameContext.normalizeLoaderName(context.loaderName());
		try (ZipFile zip = new ZipFile(jar.toFile())) {
			if (AutoUpgradeConstants.LOADER_FABRIC.equals(loader)) {
				return inspectFabricJar(zip, context);
			}
			if (AutoUpgradeConstants.LOADER_NEOFORGE.equals(loader) || AutoUpgradeConstants.LOADER_FORGE.equals(loader)) {
				return inspectTomlJar(zip, context, loader);
			}
			return Result.incompatible(null, null, "local.reason.loader_constraint", "unsupported loader " + loader);
		} catch (IOException e) {
			return Result.incompatible(null, null, "local.reason.metadata_corrupt", "unreadable jar: " + brief(e.getMessage()));
		}
	}

	private static Result inspectFabricJar(ZipFile zip, GameContext context) throws IOException {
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
		if (zip.getEntry("META-INF/neoforge.mods.toml") != null || zip.getEntry("META-INF/mods.toml") != null) {
			return Result.incompatible(null, null, "local.reason.wrong_loader", "NeoForge or Forge mod metadata is present; current loader is fabric");
		}
		return Result.incompatible(null, null, "local.reason.metadata_missing", "neither fabric.mod.json nor quilt.mod.json is present");
	}

	private static Result inspectTomlJar(ZipFile zip, GameContext context, String loader) throws IOException {
		String entryName = null;
		ZipEntry entry = null;
		if (AutoUpgradeConstants.LOADER_NEOFORGE.equals(loader)) {
			entryName = "META-INF/neoforge.mods.toml";
			entry = zip.getEntry(entryName);
			if (entry == null && context != null && "1.20.1".equals(context.minecraftVersion())) {
				entryName = "META-INF/mods.toml";
				entry = zip.getEntry(entryName);
			}
		} else {
			entryName = "META-INF/mods.toml";
			entry = zip.getEntry(entryName);
		}
		if (entry == null) {
			if (zip.getEntry("fabric.mod.json") != null || zip.getEntry("quilt.mod.json") != null) {
				return Result.incompatible(null, null, "local.reason.wrong_loader", "Fabric or Quilt metadata is present; current loader is " + loader);
			}
			if (AutoUpgradeConstants.LOADER_NEOFORGE.equals(loader)) {
				if (zip.getEntry("META-INF/mods.toml") != null) {
					return Result.incompatible(null, null, "local.reason.wrong_loader", "META-INF/mods.toml is present; current loader is " + loader + " " + (context == null ? "" : context.minecraftVersion()));
				}
			} else if (zip.getEntry("META-INF/neoforge.mods.toml") != null) {
				return Result.incompatible(null, null, "local.reason.wrong_loader", "META-INF/neoforge.mods.toml is present; current loader is " + loader);
			}
			return Result.incompatible(null, null, "local.reason.metadata_missing", entryName + " is not present");
		}
		String toml = readEntry(zip, entry);
		if (toml == null) {
			return Result.incompatible(null, null, "local.reason.metadata_corrupt", entryName + " is too large");
		}
		ModsToml.Parsed parsed;
		try {
			parsed = ModsToml.parse(toml);
		} catch (RuntimeException e) {
			return Result.incompatible(null, null, "local.reason.metadata_corrupt", entryName + ": " + brief(e.getMessage()));
		}
		return evaluateToml(parsed, context, loader, entryName, zip);
	}

	static Result evaluateToml(ModsToml.Parsed parsed, GameContext context, String loader, String metadataName, ZipFile zip) {
		Optional<ModsToml.ModEntry> primary = parsed.primaryMod();
		if (primary.isEmpty()) {
			return Result.incompatible(null, null, "local.reason.metadata_invalid", metadataName + " has no [[mods]] entry with modId");
		}
		String id = primary.get().modId();
		String version = resolveJarVersion(zip, primary.get().version());
		List<ModsToml.Dependency> dependencies = parsed.requiredDependencies(id);
		ModsToml.Dependency minecraft = findDependency(dependencies, "minecraft");
		if (minecraft == null) {
			return Result.incompatible(id, version, "local.reason.missing_constraint", "dependencies." + id + "[minecraft]");
		}
		ConstraintOutcome minecraftOutcome = checkMavenConstraint(minecraft.versionRange(), context.minecraftVersion(), "local.reason.mc_constraint", "minecraft", 26);
		if (!minecraftOutcome.ok()) {
			return Result.incompatible(id, version, minecraftOutcome.failureKey(), minecraftOutcome.detail());
		}
		List<String> loaderDependencyIds = AutoUpgradeConstants.LOADER_NEOFORGE.equals(loader) ? List.of("neoforge", "forge") : List.of("forge");
		String loaderDependencyId = null;
		ModsToml.Dependency loaderDependency = null;
		for (String candidate : loaderDependencyIds) {
			ModsToml.Dependency found = findDependency(dependencies, candidate);
			if (found != null) {
				loaderDependencyId = candidate;
				loaderDependency = found;
				break;
			}
		}
		if (loaderDependency == null) {
			return Result.incompatible(id, version, "local.reason.missing_constraint", "dependencies." + id + "[" + String.join("|", loaderDependencyIds) + "]");
		}
		int loaderEra = "neoforge".equals(loaderDependencyId) ? loaderEraMajor(context.loaderVersion()) : 0;
		ConstraintOutcome loaderOutcome = checkMavenConstraint(loaderDependency.versionRange(), context.loaderVersion(), "local.reason.loader_constraint", loaderDependencyId, loaderEra);
		if (!loaderOutcome.ok()) {
			return Result.incompatible(id, version, loaderOutcome.failureKey(), loaderOutcome.detail());
		}
		return Result.compatible(id, version);
	}

	private static int loaderEraMajor(String loaderVersion) {
		try {
			int major = SemanticVersion.parse(loaderVersion).component(0);
			if (major >= 26) {
				return 26;
			}
			if (major >= 40) {
				return 40;
			}
			return 0;
		} catch (RuntimeException e) {
			return 0;
		}
	}

	private static ModsToml.Dependency findDependency(List<ModsToml.Dependency> dependencies, String modId) {
		for (ModsToml.Dependency dependency : dependencies) {
			if (dependency.modId() != null && dependency.modId().trim().equalsIgnoreCase(modId)) {
				return dependency;
			}
		}
		return null;
	}

	private static ConstraintOutcome checkMavenConstraint(String versionRange, String current, String mismatchKey, String label, int eraMajor) {
		if (versionRange == null || versionRange.isBlank()) {
			return ConstraintOutcome.failure("local.reason.missing_constraint", "dependencies." + label + ".versionRange");
		}
		boolean matches;
		try {
			matches = MavenVersionRange.matchesInEra(versionRange, current, eraMajor);
		} catch (RuntimeException e) {
			return ConstraintOutcome.failure("local.reason.invalid_constraint", "dependencies." + label + ": " + brief(e.getMessage()));
		}
		if (!matches) {
			return ConstraintOutcome.failure(mismatchKey, "requires " + versionRange + "; current " + current);
		}
		return ConstraintOutcome.success();
	}

	private static String resolveJarVersion(ZipFile zip, String version) {
		if (version == null || (!version.contains("${file.jarVersion}") && !version.contains("${version}"))) {
			return version;
		}
		String manifestVersion = readManifestVersion(zip);
		if (manifestVersion == null) {
			return version;
		}
		return version.replace("${file.jarVersion}", manifestVersion).replace("${version}", manifestVersion);
	}

	private static String readManifestVersion(ZipFile zip) {
		ZipEntry entry = zip.getEntry("META-INF/MANIFEST.MF");
		if (entry == null) {
			return null;
		}
		try {
			String manifest = readEntry(zip, entry);
			if (manifest == null) {
				return null;
			}
			String implementation = null;
			String specification = null;
			for (String line : manifest.split("\\r?\\n")) {
				if (line.regionMatches(true, 0, "Implementation-Version:", 0, "Implementation-Version:".length())) {
					implementation = line.substring("Implementation-Version:".length()).trim();
				} else if (line.regionMatches(true, 0, "Specification-Version:", 0, "Specification-Version:".length())) {
					specification = line.substring("Specification-Version:".length()).trim();
				}
			}
			if (implementation != null && !implementation.isBlank()) {
				return implementation;
			}
			return specification == null || specification.isBlank() ? null : specification;
		} catch (IOException | RuntimeException e) {
			return null;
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
			ModMetadata best = null;
			ZipEntry fabricEntry = zip.getEntry("fabric.mod.json");
			if (fabricEntry != null) {
				try {
					String json = readEntry(zip, fabricEntry);
					if (json != null) {
						JsonElement parsed = JsonParser.parseString(json);
						if (parsed.isJsonObject()) {
							JsonObject root = parsed.getAsJsonObject();
							String id = optionalNonBlank(root, "id");
							if (id != null) {
								best = preferMetadata(best, new ModMetadata(id, optionalNonBlank(root, "version")));
							}
						}
					}
				} catch (IOException | RuntimeException ignored) {
				}
			}
			ZipEntry quiltEntry = zip.getEntry("quilt.mod.json");
			if (quiltEntry != null) {
				try {
					String json = readEntry(zip, quiltEntry);
					if (json != null) {
						JsonElement parsed = JsonParser.parseString(json);
						if (parsed.isJsonObject()) {
							JsonElement loader = parsed.getAsJsonObject().get("quilt_loader");
							if (loader != null && loader.isJsonObject()) {
								JsonObject quiltLoader = loader.getAsJsonObject();
								String id = optionalNonBlank(quiltLoader, "id");
								if (id != null) {
									best = preferMetadata(best, new ModMetadata(id, optionalNonBlank(quiltLoader, "version")));
								}
							}
						}
					}
				} catch (IOException | RuntimeException ignored) {
				}
			}
			ModMetadata tomlMetadata = readTomlMetadataLenient(zip);
			if (tomlMetadata != null) {
				best = preferMetadata(best, tomlMetadata);
			}
			return Optional.ofNullable(best);
		} catch (IOException | RuntimeException ignored) {
			return Optional.empty();
		}
	}

	public static List<String> requiredDependencyIds(Path jar) {
		if (jar == null || !java.nio.file.Files.isRegularFile(jar)) {
			return List.of();
		}
		LinkedHashSet<String> ids = new LinkedHashSet<>();
		try (ZipFile zip = new ZipFile(jar.toFile())) {
			LinkedHashSet<String> bundled = new LinkedHashSet<>();
			collectBundledModIds(zip, bundled);
			ZipEntry fabricEntry = zip.getEntry("fabric.mod.json");
			if (fabricEntry != null) {
				try {
					String json = readEntry(zip, fabricEntry);
					if (json != null) {
						JsonElement parsed = JsonParser.parseString(json);
						if (parsed.isJsonObject()) {
							JsonElement depends = parsed.getAsJsonObject().get("depends");
							if (depends != null && depends.isJsonObject()) {
								for (String modId : depends.getAsJsonObject().keySet()) {
									addDependencyId(ids, bundled, modId);
								}
							}
						}
					}
				} catch (IOException | RuntimeException ignored) {
				}
			}
			ZipEntry quiltEntry = zip.getEntry("quilt.mod.json");
			if (quiltEntry != null) {
				try {
					String json = readEntry(zip, quiltEntry);
					if (json != null) {
						JsonElement parsed = JsonParser.parseString(json);
						if (parsed.isJsonObject()) {
							JsonElement loader = parsed.getAsJsonObject().get("quilt_loader");
							if (loader != null && loader.isJsonObject()) {
								JsonElement depends = loader.getAsJsonObject().get("depends");
								if (depends != null && depends.isJsonArray()) {
									for (JsonElement element : depends.getAsJsonArray()) {
										if (element != null && element.isJsonObject()) {
											JsonObject object = element.getAsJsonObject();
											JsonElement optional = object.get("optional");
											if (optional != null && optional.isJsonPrimitive() && optional.getAsJsonPrimitive().isBoolean() && optional.getAsBoolean()) {
												continue;
											}
											JsonElement id = object.get("id");
											if (id != null && id.isJsonPrimitive() && id.getAsJsonPrimitive().isString()) {
												addDependencyId(ids, bundled, id.getAsString());
											}
										}
									}
								}
							}
						}
					}
				} catch (IOException | RuntimeException ignored) {
				}
			}
			for (String entryName : new String[] {"META-INF/neoforge.mods.toml", "META-INF/mods.toml"}) {
				ZipEntry entry = zip.getEntry(entryName);
				if (entry == null) {
					continue;
				}
				try {
					String toml = readEntry(zip, entry);
					if (toml == null) {
						continue;
					}
					ModsToml.Parsed parsed = ModsToml.parse(toml);
					Optional<ModsToml.ModEntry> primary = parsed.primaryMod();
					if (primary.isPresent() && primary.get().modId() != null) {
						for (ModsToml.Dependency dependency : parsed.requiredDependencies(primary.get().modId())) {
							addDependencyId(ids, bundled, dependency.modId());
						}
					}
				} catch (IOException | RuntimeException ignored) {
				}
			}
		} catch (IOException | RuntimeException ignored) {
			return List.of();
		}
		return new ArrayList<>(ids);
	}

	private static void collectBundledModIds(ZipFile zip, Set<String> bundled) {
		Set<String> candidates = new LinkedHashSet<>();
		ZipEntry fabricEntry = zip.getEntry("fabric.mod.json");
		if (fabricEntry != null) {
			try {
				String json = readEntry(zip, fabricEntry);
				if (json != null) {
					JsonElement parsed = JsonParser.parseString(json);
					if (parsed.isJsonObject()) {
						JsonElement jars = parsed.getAsJsonObject().get("jars");
						if (jars != null && jars.isJsonArray()) {
							for (JsonElement element : jars.getAsJsonArray()) {
								if (element != null && element.isJsonObject()) {
									JsonElement file = element.getAsJsonObject().get("file");
									if (file != null && file.isJsonPrimitive() && file.getAsJsonPrimitive().isString()) {
										candidates.add(file.getAsString());
									}
								} else if (element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
									candidates.add(element.getAsString());
								}
							}
						}
					}
				}
			} catch (IOException | RuntimeException ignored) {
			}
		}
		var entries = zip.entries();
		while (entries.hasMoreElements()) {
			ZipEntry entry = entries.nextElement();
			String name = entry.getName();
			if (!entry.isDirectory() && name.endsWith(".jar") && (name.startsWith("META-INF/jars/") || name.startsWith("META-INF/jarjar/"))) {
				candidates.add(name);
			}
		}
		int processed = 0;
		for (String name : candidates) {
			if (processed++ >= 256) {
				break;
			}
			ZipEntry nested = zip.getEntry(name);
			if (nested == null || nested.isDirectory()) {
				continue;
			}
			try (ZipInputStream nestedZip = new ZipInputStream(zip.getInputStream(nested), StandardCharsets.UTF_8)) {
				ZipEntry inner;
				while ((inner = nestedZip.getNextEntry()) != null) {
					if (inner.isDirectory()) {
						continue;
					}
					String innerName = inner.getName();
					if (!innerName.equals("fabric.mod.json") && !innerName.equals("quilt.mod.json")
						&& !innerName.equals("META-INF/neoforge.mods.toml") && !innerName.equals("META-INF/mods.toml")) {
						continue;
					}
					byte[] bytes = readStreamLimited(nestedZip, MAX_NESTED_METADATA_BYTES);
					if (bytes == null) {
						break;
					}
					String id = extractModId(innerName, new String(bytes, StandardCharsets.UTF_8));
					if (id != null && !id.isBlank()) {
						bundled.add(id.toLowerCase(Locale.ROOT));
					}
					break;
				}
			} catch (IOException | RuntimeException ignored) {
			}
		}
	}

	private static byte[] readStreamLimited(InputStream in, long limit) throws IOException {
		java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
		byte[] buffer = new byte[8192];
		long total = 0;
		int read;
		while ((read = in.read(buffer)) != -1) {
			total += read;
			if (total > limit) {
				return null;
			}
			out.write(buffer, 0, read);
		}
		return out.toByteArray();
	}

	private static String extractModId(String entryName, String text) {
		try {
			if ("fabric.mod.json".equals(entryName)) {
				JsonElement parsed = JsonParser.parseString(text);
				if (parsed.isJsonObject()) {
					JsonElement id = parsed.getAsJsonObject().get("id");
					return id != null && id.isJsonPrimitive() ? id.getAsString() : null;
				}
			} else if ("quilt.mod.json".equals(entryName)) {
				JsonElement parsed = JsonParser.parseString(text);
				if (parsed.isJsonObject()) {
					JsonElement loader = parsed.getAsJsonObject().get("quilt_loader");
					if (loader != null && loader.isJsonObject()) {
						JsonElement id = loader.getAsJsonObject().get("id");
						return id != null && id.isJsonPrimitive() ? id.getAsString() : null;
					}
				}
			} else {
				ModsToml.Parsed parsed = ModsToml.parse(text);
				Optional<ModsToml.ModEntry> primary = parsed.primaryMod();
				if (primary.isPresent()) {
					return primary.get().modId();
				}
			}
		} catch (RuntimeException ignored) {
		}
		return null;
	}

	private static void addDependencyId(LinkedHashSet<String> ids, Set<String> bundled, String modId) {
		if (modId == null) {
			return;
		}
		String trimmed = modId.trim();
		String lower = trimmed.toLowerCase(Locale.ROOT);
		if (trimmed.isEmpty() || PLATFORM_DEPENDENCIES.contains(lower) || bundled.contains(lower)) {
			return;
		}
		ids.add(trimmed);
	}

	public static Optional<Result> explicitRemoteIncompatibility(Path jar, GameContext context) {
		Result result = inspectJar(jar, context);
		if (result == null || result.compatible()) {
			return Optional.empty();
		}
		String reason = result.reasonKey();
		if ("local.reason.mc_constraint".equals(reason) || "local.reason.loader_constraint".equals(reason)
			|| "local.reason.java_constraint".equals(reason) || "local.reason.wrong_loader".equals(reason)) {
			return Optional.of(result);
		}
		return Optional.empty();
	}

	private static ModMetadata preferMetadata(ModMetadata current, ModMetadata candidate) {
		if (current == null) {
			return candidate;
		}
		if (isPlaceholderVersion(current.version()) && !isPlaceholderVersion(candidate.version())) {
			return candidate;
		}
		return current;
	}

	private static boolean isPlaceholderVersion(String version) {
		return version != null && (version.contains("${version}") || version.contains("${file.jarVersion}"));
	}

	private static ModMetadata readTomlMetadataLenient(ZipFile zip) {
		for (String entryName : new String[] {"META-INF/neoforge.mods.toml", "META-INF/mods.toml"}) {
			ZipEntry entry = zip.getEntry(entryName);
			if (entry == null) {
				continue;
			}
			String toml;
			try {
				toml = readEntry(zip, entry);
			} catch (IOException e) {
				continue;
			}
			if (toml == null) {
				continue;
			}
			try {
				ModsToml.Parsed parsed = ModsToml.parse(toml);
				Optional<ModsToml.ModEntry> primary = parsed.primaryMod();
				if (primary.isPresent()) {
					String id = primary.get().modId();
					if (id != null && !id.isBlank()) {
						String version = resolveJarVersion(zip, primary.get().version());
						return new ModMetadata(id, version == null || version.isBlank() ? null : version);
					}
				}
			} catch (RuntimeException ignored) {
			}
		}
		return null;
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
