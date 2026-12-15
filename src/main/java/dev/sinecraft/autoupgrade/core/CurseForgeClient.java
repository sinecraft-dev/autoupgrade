package dev.sinecraft.autoupgrade.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

public final class CurseForgeClient implements CurseForgeApi {
	public static final String DEFAULT_BASE_URL = "https://api.curseforge.com/v1";
	public static final long MINECRAFT_GAME_ID = 432L;
	public static final int CLASS_MODS = 6;
	public static final int CLASS_RESOURCE_PACKS = 12;
	public static final int CLASS_SHADER_PACKS = 6552;
	private static final int FILE_PAGE_SIZE = 50;
	private static final int MAX_FILE_PAGES = 6;
	private static final int FINGERPRINT_BATCH = 100;
	private static final long MAX_JSON_BYTES = 16L * 1024 * 1024;
	private static final Pattern NUMERIC_ID = Pattern.compile("[0-9]{1,20}");
	private static final Pattern MC_VERSION = Pattern.compile("[0-9]+\\.[0-9]+(?:\\.[0-9]+)?");
	private static final Gson API_GSON = new GsonBuilder().disableHtmlEscaping().create();

	private final HttpsTransport transport;
	private final String apiKey;
	private final String baseUrl;
	private final Map<Long, ModInfo> modInfoCache = new ConcurrentHashMap<>();

	public CurseForgeClient(String userAgent, String apiKey) {
		this(userAgent, apiKey, DEFAULT_BASE_URL);
	}

	CurseForgeClient(String userAgent, String apiKey, String baseUrl) {
		this.transport = new HttpsTransport(userAgent);
		this.apiKey = apiKey == null || apiKey.isBlank() ? null : apiKey.trim();
		String base = baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE_URL : baseUrl.trim();
		while (base.endsWith("/")) {
			base = base.substring(0, base.length() - 1);
		}
		this.baseUrl = base;
	}

	public static CurseForgeClient fromEnvironment(String userAgent) {
		String key = System.getenv("CURSEFORGE_API_KEY");
		return new CurseForgeClient(userAgent, key);
	}

	@Override
	public boolean isConfigured() {
		return apiKey != null;
	}

	private Map<String, String> apiHeaders() {
		if (apiKey == null) {
			return Map.of();
		}
		return Map.of("x-api-key", apiKey);
	}

	private void requireConfigured() throws AutoUpgradeException {
		if (apiKey == null) {
			throw new AutoUpgradeException("remote.reason.curseforge_key_missing", "CURSEFORGE_API_KEY");
		}
	}

	@Override
	public Map<Long, ModrinthModels.VersionInfo> lookupByFingerprints(List<Long> fingerprints) throws AutoUpgradeException {
		requireConfigured();
		if (fingerprints == null || fingerprints.isEmpty()) {
			return Map.of();
		}
		Set<Long> unique = new LinkedHashSet<>();
		for (Long fingerprint : fingerprints) {
			if (fingerprint != null) {
				unique.add(fingerprint);
			}
		}
		List<Long> all = new ArrayList<>(unique);
		Map<Long, ModrinthModels.VersionInfo> result = new LinkedHashMap<>();
		for (int start = 0; start < all.size(); start += FINGERPRINT_BATCH) {
			List<Long> batch = all.subList(start, Math.min(all.size(), start + FINGERPRINT_BATCH));
			Map<String, Object> body = new LinkedHashMap<>();
			body.put("fingerprints", batch);
			byte[] payload = JsonSupport.COMPACT_GSON.toJson(body).getBytes(StandardCharsets.UTF_8);
			String url = baseUrl + "/fingerprints/" + MINECRAFT_GAME_ID;
			byte[] response = transport.requestJson("POST", url, payload, apiHeaders(), Duration.ofSeconds(30), MAX_JSON_BYTES);
			Map<Long, FileInfo> files = parseFingerprintMatches(response);
			for (Map.Entry<Long, FileInfo> entry : files.entrySet()) {
				FileInfo file = entry.getValue();
				if (file == null || file.modId <= 0) {
					continue;
				}
				ModInfo mod = findModInfo(file.modId);
				BundleKind kind = mod == null ? null : kindFromClassId(mod.classId);
				if (kind == null) {
					continue;
				}
				ModrinthModels.VersionInfo version = convertFile(file, kind);
				if (version != null) {
					result.put(entry.getKey(), version);
				}
			}
		}
		return result;
	}

	@Override
	public List<ModrinthModels.VersionInfo> getProjectVersions(String modId) throws AutoUpgradeException {
		requireConfigured();
		if (modId == null || !NUMERIC_ID.matcher(modId).matches()) {
			throw new AutoUpgradeException("remote.reason.invalid_response", "invalid CurseForge mod id");
		}
		long id = Long.parseLong(modId);
		ModInfo mod = findModInfo(id);
		if (mod == null) {
			throw new AutoUpgradeException("remote.reason.invalid_response", "CurseForge mod metadata unavailable");
		}
		BundleKind kind = kindFromClassId(mod.classId);
		if (kind == null) {
			return List.of();
		}
		List<ModrinthModels.VersionInfo> versions = new ArrayList<>();
		for (int page = 0; page < MAX_FILE_PAGES; page++) {
			int index = page * FILE_PAGE_SIZE;
			String url = baseUrl + "/mods/" + id + "/files?pageSize=" + FILE_PAGE_SIZE + "&index=" + index;
			byte[] response = transport.requestJson("GET", url, null, apiHeaders(), Duration.ofSeconds(30), MAX_JSON_BYTES);
			List<FileInfo> files = parseFilesResponse(response);
			if (files == null) {
				throw new AutoUpgradeException("remote.reason.invalid_response", "CurseForge files");
			}
			for (FileInfo file : files) {
				ModrinthModels.VersionInfo version = convertFile(file, kind);
				if (version != null) {
					versions.add(version);
				}
			}
			if (files.size() < FILE_PAGE_SIZE) {
				break;
			}
		}
		return versions;
	}

	@Override
	public java.util.Optional<String> findModIdBySlug(String slug) throws AutoUpgradeException {
		requireConfigured();
		if (slug == null || !slug.matches("[A-Za-z0-9_-]{1,128}")) {
			return java.util.Optional.empty();
		}
		String encoded = java.net.URLEncoder.encode(slug, StandardCharsets.UTF_8).replace("+", "%20");
		String url = baseUrl + "/mods/search?gameId=" + MINECRAFT_GAME_ID + "&classId=" + CLASS_MODS + "&slug=" + encoded + "&pageSize=20";
		byte[] response = transport.requestJson("GET", url, null, apiHeaders(), Duration.ofSeconds(30), MAX_JSON_BYTES);
		try {
			JsonElement parsed = JsonParser.parseString(new String(response, StandardCharsets.UTF_8));
			if (!parsed.isJsonObject()) {
				return java.util.Optional.empty();
			}
			JsonElement data = parsed.getAsJsonObject().get("data");
			if (data == null || !data.isJsonArray()) {
				return java.util.Optional.empty();
			}
			for (JsonElement element : data.getAsJsonArray()) {
				if (!element.isJsonObject()) {
					continue;
				}
				JsonObject object = element.getAsJsonObject();
				JsonElement slugElement = object.get("slug");
				JsonElement idElement = object.get("id");
				if (slugElement != null && slugElement.isJsonPrimitive() && slugElement.getAsString().equalsIgnoreCase(slug)
					&& idElement != null && idElement.isJsonPrimitive()) {
					return java.util.Optional.of(String.valueOf(idElement.getAsLong()));
				}
			}
		} catch (RuntimeException ignored) {
		}
		return java.util.Optional.empty();
	}

	@Override
	public void downloadFile(ModrinthModels.VersionFile file, Path destination) throws AutoUpgradeException {
		if (file == null) {
			throw new AutoUpgradeException("remote.reason.invalid_file", "missing file");
		}
		ManifestValidator.requireHttpsUrl(file.url);
		PathSafety.validateFileName(file.filename);
		ModrinthModels.FileHashes hashes = file.hashes;
		boolean validSha512 = hashes != null && HashUtils.isHex(hashes.sha512, 128);
		boolean validSha256 = hashes != null && HashUtils.isHex(hashes.sha256, 64);
		boolean validSha1 = hashes != null && HashUtils.isHex(hashes.sha1, 40);
		if (!validSha512 && !validSha256 && !validSha1) {
			throw new AutoUpgradeException("remote.reason.invalid_hash", "no verifiable hash for " + file.filename);
		}
		if (hashes.sha512 != null && !hashes.sha512.isBlank() && !validSha512) {
			throw new AutoUpgradeException("remote.reason.invalid_hash", "invalid SHA-512 for " + file.filename);
		}
		if (hashes.sha256 != null && !hashes.sha256.isBlank() && !validSha256) {
			throw new AutoUpgradeException("remote.reason.invalid_hash", "invalid SHA-256 for " + file.filename);
		}
		if (hashes.sha1 != null && !hashes.sha1.isBlank() && !validSha1) {
			throw new AutoUpgradeException("remote.reason.invalid_hash", "invalid SHA-1 for " + file.filename);
		}
		if (file.size != null && file.size > AutoUpgradeConstants.MAX_DOWNLOAD_BYTES) {
			throw new AutoUpgradeException("remote.reason.file_too_large", file.filename);
		}
		transport.download(file.url, Map.of(), destination, file.size, validSha512 ? hashes.sha512 : null, validSha256 ? hashes.sha256 : null, validSha1 ? hashes.sha1 : null, file.filename);
	}

	private ModInfo findModInfo(long modId) {
		ModInfo cached = modInfoCache.get(modId);
		if (cached != null) {
			return cached;
		}
		try {
			String url = baseUrl + "/mods/" + modId;
			byte[] response = transport.requestJson("GET", url, null, apiHeaders(), Duration.ofSeconds(30), MAX_JSON_BYTES);
			JsonElement parsed = JsonParser.parseString(new String(response, StandardCharsets.UTF_8));
			if (!parsed.isJsonObject()) {
				return null;
			}
			JsonElement data = parsed.getAsJsonObject().get("data");
			if (data == null || !data.isJsonObject()) {
				return null;
			}
			ModInfo info = API_GSON.fromJson(data, ModInfo.class);
			if (info == null || info.classId <= 0) {
				return null;
			}
			modInfoCache.put(modId, info);
			return info;
		} catch (AutoUpgradeException | RuntimeException e) {
			return null;
		}
	}

	private static Map<Long, FileInfo> parseFingerprintMatches(byte[] response) throws AutoUpgradeException {
		try {
			JsonElement parsed = JsonParser.parseString(new String(response, StandardCharsets.UTF_8));
			if (!parsed.isJsonObject()) {
				throw new AutoUpgradeException("remote.reason.invalid_response", "CurseForge fingerprints");
			}
			JsonElement data = parsed.getAsJsonObject().get("data");
			if (data == null || !data.isJsonObject()) {
				return Map.of();
			}
			JsonObject dataObject = data.getAsJsonObject();
			JsonElement matchesElement = dataObject.get("exactMatches");
			if (matchesElement == null) {
				matchesElement = dataObject.get("matches");
			}
			if (matchesElement == null || !matchesElement.isJsonArray()) {
				return Map.of();
			}
			JsonArray matches = matchesElement.getAsJsonArray();
			Map<Long, FileInfo> result = new LinkedHashMap<>();
			for (JsonElement matchElement : matches) {
				if (!matchElement.isJsonObject()) {
					continue;
				}
				JsonObject match = matchElement.getAsJsonObject();
				JsonElement idElement = match.get("id");
				JsonElement fileElement = match.get("file");
				if (idElement == null || !idElement.isJsonPrimitive() || fileElement == null || !fileElement.isJsonObject()) {
					continue;
				}
				try {
					long fingerprint = idElement.getAsLong();
					FileInfo file = API_GSON.fromJson(fileElement, FileInfo.class);
					if (file != null) {
						result.put(fingerprint, file);
					}
				} catch (JsonParseException | IllegalArgumentException ignored) {
				}
			}
			return result;
		} catch (JsonParseException e) {
			throw new AutoUpgradeException("remote.reason.invalid_response", "CurseForge fingerprints");
		}
	}

	private static List<FileInfo> parseFilesResponse(byte[] response) throws AutoUpgradeException {
		try {
			JsonElement parsed = JsonParser.parseString(new String(response, StandardCharsets.UTF_8));
			if (!parsed.isJsonObject()) {
				throw new AutoUpgradeException("remote.reason.invalid_response", "CurseForge files");
			}
			JsonElement data = parsed.getAsJsonObject().get("data");
			if (data == null || !data.isJsonArray()) {
				return List.of();
			}
			List<FileInfo> files = new ArrayList<>();
			for (JsonElement element : data.getAsJsonArray()) {
				if (!element.isJsonObject()) {
					continue;
				}
				try {
					FileInfo file = API_GSON.fromJson(element, FileInfo.class);
					if (file != null && file.id > 0 && file.modId > 0) {
						files.add(file);
					}
				} catch (JsonParseException ignored) {
				}
			}
			return files;
		} catch (JsonParseException e) {
			throw new AutoUpgradeException("remote.reason.invalid_response", "CurseForge files");
		}
	}

	public static BundleKind kindFromClassId(long classId) {
		if (classId == CLASS_MODS) {
			return BundleKind.MOD;
		}
		if (classId == CLASS_RESOURCE_PACKS) {
			return BundleKind.RESOURCEPACK;
		}
		if (classId == CLASS_SHADER_PACKS) {
			return BundleKind.SHADER;
		}
		return null;
	}

	private static ModrinthModels.VersionInfo convertFile(FileInfo file, BundleKind kind) {
		if (file == null || file.id <= 0 || file.modId <= 0 || file.fileName == null || file.fileName.isBlank()) {
			return null;
		}
		try {
			PathSafety.validateFileName(file.fileName);
		} catch (AutoUpgradeException e) {
			return null;
		}
		List<String> gameVersions = new ArrayList<>();
		List<String> loaders = new ArrayList<>();
		parseGameVersions(file.gameVersions, kind, gameVersions, loaders);

		ModrinthModels.VersionFile versionFile = new ModrinthModels.VersionFile();
		versionFile.filename = file.fileName;
		versionFile.url = file.downloadUrl;
		versionFile.source = EntrySource.CURSEFORGE.jsonName();
		versionFile.size = file.fileLength > 0 ? file.fileLength : null;
		versionFile.primary = true;
		versionFile.hashes = new ModrinthModels.FileHashes();
		if (file.hashes != null) {
			for (HashEntry hash : file.hashes) {
				if (hash == null || hash.value == null) {
					continue;
				}
				String value = hash.value.trim().toLowerCase(Locale.ROOT);
				if (hash.algo == 1 && HashUtils.isHex(value, 40)) {
					versionFile.hashes.sha1 = value;
				}
			}
		}

		ModrinthModels.VersionInfo version = new ModrinthModels.VersionInfo();
		version.id = "cf-" + file.id;
		version.projectId = "curseforge:" + file.modId;
		version.source = EntrySource.CURSEFORGE.jsonName();
		version.kindHint = kind.manifestName();
		version.versionNumber = file.displayName != null && !file.displayName.isBlank() ? file.displayName : file.fileName;
		version.name = version.versionNumber;
		version.versionType = switch (file.releaseType) {
			case 1 -> "release";
			case 2 -> "beta";
			case 3 -> "alpha";
			default -> "alpha";
		};
		version.datePublished = normalizeDate(file.fileDate);
		version.gameVersions = gameVersions;
		version.loaders = loaders;
		version.files = new ArrayList<>(List.of(versionFile));
		if (kind == BundleKind.MOD && file.dependencies != null) {
			for (DependencyEntry dependency : file.dependencies) {
				if (dependency == null || dependency.modId <= 0 || dependency.modId == file.modId) {
					continue;
				}
				String type = switch (dependency.relationType) {
					case 3 -> "required";
					case 2 -> "optional";
					case 1 -> "embedded";
					case 5 -> "incompatible";
					default -> "ignored";
				};
				ModrinthModels.Dependency dep = new ModrinthModels.Dependency();
				dep.projectId = "curseforge:" + dependency.modId;
				dep.dependencyType = type;
				version.dependencies.add(dep);
			}
		}
		return version;
	}

	private static void parseGameVersions(Collection<String> raw, BundleKind kind, List<String> gameVersions, List<String> loaders) {
		if (raw != null) {
			for (String value : raw) {
				if (value == null || value.isBlank()) {
					continue;
				}
				String trimmed = value.trim();
				String lower = trimmed.toLowerCase(Locale.ROOT);
				if (MC_VERSION.matcher(trimmed).matches()) {
					if (!gameVersions.contains(trimmed)) {
						gameVersions.add(trimmed);
					}
					continue;
				}
				String loader = switch (lower) {
					case "fabric" -> AutoUpgradeConstants.LOADER_FABRIC;
					case "forge" -> AutoUpgradeConstants.LOADER_FORGE;
					case "neoforge" -> AutoUpgradeConstants.LOADER_NEOFORGE;
					case "quilt" -> "quilt";
					case "iris" -> "iris";
					case "optifine" -> "optifine";
					case "canvas" -> "canvas";
					case "minecraft" -> "minecraft";
					default -> null;
				};
				if (loader != null && !loaders.contains(loader)) {
					loaders.add(loader);
				}
			}
		}
		if (kind == BundleKind.RESOURCEPACK) {
			if (loaders.isEmpty()) {
				loaders.add("minecraft");
			}
		} else if (kind == BundleKind.SHADER) {
			boolean hasShaderLoader = false;
			for (String loader : loaders) {
				if ("iris".equals(loader) || "optifine".equals(loader) || "canvas".equals(loader)) {
					hasShaderLoader = true;
					break;
				}
			}
			if (!hasShaderLoader) {
				loaders.add("iris");
			}
		}
	}

	private static String normalizeDate(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		String trimmed = value.trim();
		try {
			return OffsetDateTime.parse(trimmed).toInstant().toString();
		} catch (RuntimeException e) {
			return trimmed;
		}
	}

	private static final class ModInfo {
		private long id;
		private long classId;
		private String name;
		private String slug;
	}

	private static final class FileInfo {
		private long id;
		private long modId;
		private String displayName;
		private String fileName;
		private int releaseType;
		private String fileDate;
		private long fileLength;
		private String downloadUrl;
		private List<String> gameVersions;
		private List<HashEntry> hashes;
		private List<DependencyEntry> dependencies;
	}

	private static final class HashEntry {
		private String value;
		private int algo;
	}

	private static final class DependencyEntry {
		private long modId;
		private int relationType;
	}
}
