package dev.sinecraft.autoupgrade.core;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class GitHubClient implements GitHubApi {
	public static final String DEFAULT_API_BASE = "https://api.github.com";
	private static final int PER_PAGE = 100;
	private static final int MAX_RELEASE_PAGES = 3;
	private static final long MAX_JSON_BYTES = 16L * 1024 * 1024;
	private static final long MAX_SIDECAR_BYTES = 64L * 1024;
	private static final long CACHE_TTL_NANOS = 120_000_000_000L;
	private static final Pattern HEX_64 = Pattern.compile("(?<![0-9A-Fa-f])[0-9A-Fa-f]{64}(?![0-9A-Fa-f])");
	private static final Pattern HEX_128 = Pattern.compile("(?<![0-9A-Fa-f])[0-9A-Fa-f]{128}(?![0-9A-Fa-f])");
	private static final Gson API_GSON = new GsonBuilder()
		.setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
		.disableHtmlEscaping()
		.create();

	private final HttpsTransport transport;
	private final String token;
	private final String apiBase;
	private final Map<String, CachedReleases> cache = new ConcurrentHashMap<>();

	public GitHubClient(String userAgent, String token) {
		this(userAgent, token, DEFAULT_API_BASE);
	}

	GitHubClient(String userAgent, String token, String apiBase) {
		this.transport = new HttpsTransport(userAgent);
		this.token = token == null || token.isBlank() ? null : token.trim();
		String base = apiBase == null || apiBase.isBlank() ? DEFAULT_API_BASE : apiBase.trim();
		while (base.endsWith("/")) {
			base = base.substring(0, base.length() - 1);
		}
		this.apiBase = base;
	}

	public static GitHubClient fromEnvironment(String userAgent) {
		String token = System.getenv("GITHUB_TOKEN");
		if (token == null || token.isBlank()) {
			token = System.getenv("GH_TOKEN");
		}
		return new GitHubClient(userAgent, token);
	}

	private Map<String, String> apiHeaders() {
		Map<String, String> headers = new LinkedHashMap<>();
		headers.put("Accept", "application/vnd.github+json");
		headers.put("X-GitHub-Api-Version", "2022-11-28");
		if (token != null) {
			headers.put("Authorization", "Bearer " + token);
		}
		return headers;
	}

	@Override
	public List<ModrinthModels.VersionInfo> getProjectVersions(String repo) throws AutoUpgradeException {
		String normalized = requireRepo(repo);
		return buildVersions(normalized, fetchReleases(normalized));
	}

	@Override
	public Optional<ModrinthModels.VersionInfo> findAssetByHash(String repo, BundleKind kind, HashUtils.Hashes localHashes, GameContext sourceContext) throws AutoUpgradeException {
		String normalized = requireRepo(repo);
		if (localHashes == null || sourceContext == null || kind == null) {
			return Optional.empty();
		}
		List<Release> releases = fetchReleases(normalized);
		for (Release release : releases) {
			if (release == null || release.draft || release.assets == null) {
				continue;
			}
			for (Asset asset : release.assets) {
				if (!isUsableAsset(asset)) {
					continue;
				}
				String text = compatibilityText(release, asset);
				if (!GitHubCompatibility.matches(kind, text, asset.name, sourceContext)) {
					continue;
				}
				AssetHash hash = resolveHash(asset, release.assets);
				if (hash == null) {
					continue;
				}
				boolean sha256Match = hash.sha256 != null && HashUtils.verifyHex(hash.sha256, localHashes.sha256());
				boolean sha512Match = hash.sha512 != null && HashUtils.verifyHex(hash.sha512, localHashes.sha512());
				if (sha256Match || sha512Match) {
					return Optional.of(buildVersion(normalized, release, asset, hash));
				}
			}
		}
		return Optional.empty();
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

	private String requireRepo(String repo) throws AutoUpgradeException {
		Optional<String> normalized = SourceHints.normalizeRepo(repo);
		if (normalized.isEmpty()) {
			throw new AutoUpgradeException("remote.reason.invalid_response", "invalid GitHub repository");
		}
		return normalized.get();
	}

	private List<Release> fetchReleases(String repo) throws AutoUpgradeException {
		CachedReleases cached = cache.get(repo);
		long now = System.nanoTime();
		if (cached != null && now - cached.fetchedAtNanos < CACHE_TTL_NANOS) {
			return cached.releases;
		}
		List<Release> releases = new ArrayList<>();
		for (int page = 1; page <= MAX_RELEASE_PAGES; page++) {
			String url = apiBase + "/repos/" + repo + "/releases?per_page=" + PER_PAGE + "&page=" + page;
			byte[] body = transport.requestJson("GET", url, null, apiHeaders(), Duration.ofSeconds(30), MAX_JSON_BYTES);
			Release[] pageReleases;
			try {
				pageReleases = API_GSON.fromJson(new String(body, StandardCharsets.UTF_8), Release[].class);
			} catch (JsonParseException e) {
				throw new AutoUpgradeException("remote.reason.invalid_response", "GitHub releases");
			}
			if (pageReleases == null) {
				break;
			}
			for (Release release : pageReleases) {
				if (release != null) {
					releases.add(release);
				}
			}
			if (pageReleases.length < PER_PAGE) {
				break;
			}
		}
		List<Release> immutable = List.copyOf(releases);
		cache.put(repo, new CachedReleases(now, immutable));
		return immutable;
	}

	private List<ModrinthModels.VersionInfo> buildVersions(String repo, List<Release> releases) {
		List<ModrinthModels.VersionInfo> versions = new ArrayList<>();
		for (Release release : releases) {
			if (release == null || release.draft || release.assets == null) {
				continue;
			}
			for (Asset asset : release.assets) {
				if (!isUsableAsset(asset)) {
					continue;
				}
				AssetHash hash = resolveHash(asset, release.assets);
				if (hash == null) {
					continue;
				}
				versions.add(buildVersion(repo, release, asset, hash));
			}
		}
		return versions;
	}

	private static ModrinthModels.VersionInfo buildVersion(String repo, Release release, Asset asset, AssetHash hash) {
		String tag = release.tagName == null ? "" : release.tagName.trim();
		String versionNumber = normalizeTag(tag);
		if (versionNumber.isBlank()) {
			versionNumber = asset.name;
		}
		ModrinthModels.VersionFile file = new ModrinthModels.VersionFile();
		file.filename = asset.name;
		file.url = asset.browserDownloadUrl;
		file.source = EntrySource.GITHUB.jsonName();
		file.size = asset.size > 0 ? asset.size : null;
		file.primary = true;
		file.hashes = new ModrinthModels.FileHashes();
		file.hashes.sha256 = hash.sha256;
		file.hashes.sha512 = hash.sha512;

		ModrinthModels.VersionInfo version = new ModrinthModels.VersionInfo();
		version.id = "gh-" + release.id + "-" + asset.id;
		version.projectId = "github:" + repo;
		version.source = EntrySource.GITHUB.jsonName();
		version.repo = repo;
		version.compatibilityText = compatibilityText(release, asset);
		version.versionNumber = versionNumber;
		version.name = release.name != null && !release.name.isBlank() ? release.name : asset.name;
		version.versionType = release.prerelease ? "beta" : "release";
		version.datePublished = release.publishedAt != null && !release.publishedAt.isBlank() ? release.publishedAt : release.createdAt;
		version.files = new ArrayList<>(List.of(file));
		return version;
	}

	private static String compatibilityText(Release release, Asset asset) {
		return asset.name + " " + (release.tagName == null ? "" : release.tagName) + " " + (release.name == null ? "" : release.name);
	}

	private static String normalizeTag(String tag) {
		if (tag == null) {
			return "";
		}
		String trimmed = tag.trim();
		if (trimmed.length() > 1 && (trimmed.charAt(0) == 'v' || trimmed.charAt(0) == 'V') && Character.isDigit(trimmed.charAt(1))) {
			return trimmed.substring(1);
		}
		return trimmed;
	}

	private static boolean isUsableAsset(Asset asset) {
		if (asset == null || asset.id <= 0 || asset.name == null || asset.name.isBlank() || asset.browserDownloadUrl == null || asset.browserDownloadUrl.isBlank()) {
			return false;
		}
		if (asset.size > AutoUpgradeConstants.MAX_DOWNLOAD_BYTES) {
			return false;
		}
		String lower = asset.name.toLowerCase(Locale.ROOT);
		if (lower.endsWith(".sha256") || lower.endsWith(".sha512") || lower.endsWith(".md5") || lower.endsWith(".asc") || lower.endsWith(".sig")) {
			return false;
		}
		try {
			PathSafety.validateFileName(asset.name);
			ManifestValidator.requireHttpsUrl(asset.browserDownloadUrl);
			return true;
		} catch (AutoUpgradeException e) {
			return false;
		}
	}

	private AssetHash resolveHash(Asset asset, List<Asset> siblings) {
		AssetHash hash = new AssetHash();
		if (asset.digest != null && !asset.digest.isBlank()) {
			String digest = asset.digest.trim();
			int colon = digest.indexOf(':');
			String algorithm = colon > 0 ? digest.substring(0, colon).toLowerCase(Locale.ROOT) : "sha256";
			String value = colon > 0 ? digest.substring(colon + 1) : digest;
			if ("sha256".equals(algorithm) && HashUtils.isHex(value, 64)) {
				hash.sha256 = value.toLowerCase(Locale.ROOT);
				return hash;
			}
			if ("sha512".equals(algorithm) && HashUtils.isHex(value, 128)) {
				hash.sha512 = value.toLowerCase(Locale.ROOT);
				return hash;
			}
		}
		if (siblings != null) {
			String sha256 = fetchSidecarHash(asset, siblings, ".sha256", 64);
			if (sha256 != null) {
				hash.sha256 = sha256;
				return hash;
			}
			String sha512 = fetchSidecarHash(asset, siblings, ".sha512", 128);
			if (sha512 != null) {
				hash.sha512 = sha512;
				return hash;
			}
		}
		return hash.sha256 == null && hash.sha512 == null ? null : hash;
	}

	private String fetchSidecarHash(Asset asset, List<Asset> siblings, String suffix, int hexLength) {
		String sidecarName = asset.name + suffix;
		for (Asset sibling : siblings) {
			if (sibling == null || sibling.name == null || sibling.browserDownloadUrl == null || !sibling.name.equalsIgnoreCase(sidecarName)) {
				continue;
			}
			try {
				ManifestValidator.requireHttpsUrl(sibling.browserDownloadUrl);
				byte[] bytes = transport.requestJson("GET", sibling.browserDownloadUrl, null, apiHeaders(), Duration.ofSeconds(20), MAX_SIDECAR_BYTES);
				String text = new String(bytes, StandardCharsets.UTF_8);
				Matcher matcher = (hexLength == 64 ? HEX_64 : HEX_128).matcher(text);
				if (matcher.find()) {
					return matcher.group().toLowerCase(Locale.ROOT);
				}
			} catch (AutoUpgradeException | RuntimeException ignored) {
			}
			return null;
		}
		return null;
	}

	private static final class CachedReleases {
		private final long fetchedAtNanos;
		private final List<Release> releases;

		private CachedReleases(long fetchedAtNanos, List<Release> releases) {
			this.fetchedAtNanos = fetchedAtNanos;
			this.releases = releases;
		}
	}

	private static final class Release {
		private long id;
		private String tagName;
		private String name;
		private boolean draft;
		private boolean prerelease;
		private String publishedAt;
		private String createdAt;
		private List<Asset> assets;
	}

	private static final class Asset {
		private long id;
		private String name;
		private long size;
		private String digest;
		private String browserDownloadUrl;
	}

	private static final class AssetHash {
		private String sha256;
		private String sha512;
	}
}
