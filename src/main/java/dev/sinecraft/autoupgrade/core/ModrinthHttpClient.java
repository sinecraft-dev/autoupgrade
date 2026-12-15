package dev.sinecraft.autoupgrade.core;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

public final class ModrinthHttpClient implements ModrinthApi {
	public static final String DEFAULT_BASE_URL = "https://api.modrinth.com/v2";
	private static final Gson API_GSON = new GsonBuilder()
		.setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
		.disableHtmlEscaping()
		.create();
	private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9_-]{1,128}");
	private static final int MAX_ATTEMPTS = 3;
	private static final int MAX_REDIRECTS = 3;
	private static final int BATCH_SIZE = 50;
	private static final long MAX_JSON_BYTES = 16L * 1024 * 1024;

	private final String userAgent;
	private final String baseUrl;
	private final HttpClient client;

	public ModrinthHttpClient(String userAgent) {
		this(userAgent, DEFAULT_BASE_URL);
	}

	public ModrinthHttpClient(String userAgent, String baseUrl) {
		this.userAgent = userAgent;
		this.baseUrl = stripTrailingSlash(baseUrl);
		this.client = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(12))
			.followRedirects(HttpClient.Redirect.NEVER)
			.version(HttpClient.Version.HTTP_1_1)
			.build();
	}

	private static String stripTrailingSlash(String value) {
		String result = value;
		while (result.endsWith("/")) {
			result = result.substring(0, result.length() - 1);
		}
		return result;
	}

	@Override
	public LookupResult lookupVersionsBySha1(List<String> sha1Hashes) throws AutoUpgradeException {
		if (sha1Hashes == null || sha1Hashes.isEmpty()) {
			return LookupResult.empty();
		}
		Set<String> unique = new LinkedHashSet<>();
		for (String hash : sha1Hashes) {
			if (!HashUtils.isHex(hash, 40)) {
				throw new AutoUpgradeException("remote.reason.invalid_hash", "expected 40-character SHA-1");
			}
			unique.add(hash.toLowerCase(Locale.ROOT));
		}
		List<String> all = new ArrayList<>(unique);
		Map<String, ModrinthModels.VersionInfo> matches = new LinkedHashMap<>();
		int failedBatches = 0;
		int totalBatches = 0;
		for (int start = 0; start < all.size(); start += BATCH_SIZE) {
			totalBatches++;
			List<String> batch = all.subList(start, Math.min(all.size(), start + BATCH_SIZE));
			Map<String, Object> requestBody = new LinkedHashMap<>();
			requestBody.put("hashes", batch);
			requestBody.put("algorithm", "sha1");
			byte[] body = JsonSupport.COMPACT_GSON.toJson(requestBody).getBytes(StandardCharsets.UTF_8);
			try {
				byte[] response = requestJson("POST", "/version_files", body, Duration.ofSeconds(30));
				JsonElement parsed = JsonParser.parseString(new String(response, StandardCharsets.UTF_8));
				if (!parsed.isJsonObject()) {
					throw new AutoUpgradeException("remote.reason.invalid_response", "version_files");
				}
				JsonObject object = parsed.getAsJsonObject();
				for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
					try {
						ModrinthModels.VersionInfo version = API_GSON.fromJson(entry.getValue(), ModrinthModels.VersionInfo.class);
						if (version != null) {
							matches.put(entry.getKey().toLowerCase(Locale.ROOT), version);
						}
					} catch (JsonParseException ignored) {
					}
				}
			} catch (AutoUpgradeException | JsonParseException e) {
				failedBatches++;
			}
		}
		return new LookupResult(matches, failedBatches, totalBatches);
	}

	@Override
	public List<ModrinthModels.VersionInfo> getProjectVersions(String projectId) throws AutoUpgradeException {
		requireSafeId(projectId, "project id");
		byte[] response = requestJson("GET", "/project/" + projectId + "/version", null, Duration.ofSeconds(30));
		return parseVersionList(response);
	}

	@Override
	public ModrinthModels.VersionInfo getVersion(String versionId) throws AutoUpgradeException {
		requireSafeId(versionId, "version id");
		byte[] response = requestJson("GET", "/version/" + versionId, null, Duration.ofSeconds(30));
		return parseVersion(response);
	}

	@Override
	public Map<String, ModrinthModels.ProjectInfo> getProjects(Collection<String> projectIds) throws AutoUpgradeException {
		if (projectIds == null || projectIds.isEmpty()) {
			return Map.of();
		}
		Set<String> unique = new TreeSet<>();
		for (String id : projectIds) {
			requireSafeId(id, "project id");
			unique.add(id);
		}
		List<String> all = new ArrayList<>(unique);
		Map<String, ModrinthModels.ProjectInfo> result = new LinkedHashMap<>();
		for (int start = 0; start < all.size(); start += BATCH_SIZE) {
			List<String> batch = all.subList(start, Math.min(all.size(), start + BATCH_SIZE));
			String idsJson = JsonSupport.COMPACT_GSON.toJson(batch);
			String query = "/projects?ids=" + encodeQuery(idsJson);
			byte[] response = requestJson("GET", query, null, Duration.ofSeconds(30));
			try {
				ModrinthModels.ProjectInfo[] projects = API_GSON.fromJson(new String(response, StandardCharsets.UTF_8), ModrinthModels.ProjectInfo[].class);
				if (projects != null) {
					for (ModrinthModels.ProjectInfo project : projects) {
						if (project != null && project.id != null) {
							result.put(project.id, project);
						}
					}
				}
			} catch (JsonParseException e) {
				throw new AutoUpgradeException("remote.reason.invalid_response", "projects");
			}
		}
		return result;
	}

	@Override
	public ModrinthModels.ProjectInfo getProjectBySlug(String slug) throws AutoUpgradeException {
		requireSafeId(slug, "project slug");
		byte[] response = requestJson("GET", "/project/" + slug, null, Duration.ofSeconds(30));
		try {
			ModrinthModels.ProjectInfo project = API_GSON.fromJson(new String(response, StandardCharsets.UTF_8), ModrinthModels.ProjectInfo.class);
			if (project == null || project.id == null) {
				throw new AutoUpgradeException("remote.reason.invalid_response", "project");
			}
			return project;
		} catch (JsonParseException e) {
			throw new AutoUpgradeException("remote.reason.invalid_response", "project");
		}
	}

	@Override
	public void downloadFile(ModrinthModels.VersionFile file, Path destination) throws AutoUpgradeException {
		if (file == null) {
			throw new AutoUpgradeException("remote.reason.invalid_file", "missing file");
		}
		ManifestValidator.requireHttpsUrl(file.url);
		PathSafety.validateFileName(file.filename);
		if (file.hashes == null || !HashUtils.isHex(file.hashes.sha512, 128)) {
			throw new AutoUpgradeException("remote.reason.invalid_hash", "missing SHA-512 for " + file.filename);
		}
		if (file.hashes.sha1 != null && !file.hashes.sha1.isBlank() && !HashUtils.isHex(file.hashes.sha1, 40)) {
			throw new AutoUpgradeException("remote.reason.invalid_hash", "invalid SHA-1 for " + file.filename);
		}
		if (file.size != null && file.size > AutoUpgradeConstants.MAX_DOWNLOAD_BYTES) {
			throw new AutoUpgradeException("remote.reason.file_too_large", file.filename);
		}
		Path target = destination.toAbsolutePath().normalize();
		AutoUpgradeException lastError = null;
		for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
			try {
				Files.createDirectories(target.getParent());
				Files.deleteIfExists(target);
				downloadOnce(file, target);
				HashUtils.Hashes actual = HashUtils.hash(target);
				if (file.size != null && file.size > 0 && actual.size() != file.size) {
					throw new RetryableDownload(new AutoUpgradeException("remote.reason.size_mismatch", file.filename + " (expected " + file.size + ", got " + actual.size() + ")"));
				}
				if (!HashUtils.verifyHex(file.hashes.sha512, actual.sha512())) {
					throw new RetryableDownload(new AutoUpgradeException("remote.reason.hash_mismatch", file.filename + " SHA-512"));
				}
				if (file.hashes.sha1 != null && !file.hashes.sha1.isBlank() && !HashUtils.verifyHex(file.hashes.sha1, actual.sha1())) {
					throw new RetryableDownload(new AutoUpgradeException("remote.reason.hash_mismatch", file.filename + " SHA-1"));
				}
				return;
			} catch (RetryableDownload retryable) {
				lastError = retryable.error;
				deleteQuietly(target);
				if (attempt < MAX_ATTEMPTS) {
					sleepBackoff(attempt);
				}
			} catch (IOException e) {
				lastError = new AutoUpgradeException("remote.reason.network_error", e.getClass().getSimpleName(), true);
				deleteQuietly(target);
				if (attempt < MAX_ATTEMPTS) {
					sleepBackoff(attempt);
				}
			}
		}
		deleteQuietly(target);
		throw lastError != null ? lastError : new AutoUpgradeException("remote.reason.download_failed", file.filename);
	}

	private void downloadOnce(ModrinthModels.VersionFile file, Path target) throws IOException, AutoUpgradeException {
		URI uri = URI.create(file.url);
		HttpResponse<InputStream> response = sendWithRedirects(uri, "GET", null, Duration.ofMinutes(5), "application/octet-stream", 0);
		int status = response.statusCode();
		try (InputStream in = response.body()) {
			if (status != 200) {
				if (isRetryableStatus(status)) {
					throw new RetryableDownload(new AutoUpgradeException("remote.reason.download_failed", file.filename + " (HTTP " + status + ")", true));
				}
				throw new AutoUpgradeException("remote.reason.download_failed", file.filename + " (HTTP " + status + ")");
			}
			try (OutputStream out = Files.newOutputStream(target, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
				byte[] buffer = new byte[65536];
				long total = 0;
				int read;
				while ((read = in.read(buffer)) != -1) {
					total += read;
					if (total > AutoUpgradeConstants.MAX_DOWNLOAD_BYTES) {
						throw new AutoUpgradeException("remote.reason.file_too_large", file.filename);
					}
					out.write(buffer, 0, read);
				}
			}
		}
	}

	private byte[] requestJson(String method, String path, byte[] body, Duration timeout) throws AutoUpgradeException {
		URI uri;
		try {
			uri = URI.create(baseUrl + path);
		} catch (IllegalArgumentException e) {
			throw new AutoUpgradeException("remote.reason.http_error", "invalid request URI");
		}
		String label = method + " " + path;
		for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
			try {
				HttpResponse<InputStream> response = sendWithRedirects(uri, method, body, timeout, "application/json", 0);
				int status = response.statusCode();
				try (InputStream in = response.body()) {
					if (status == 200) {
						return IoUtils.readAllBytesLimited(in, MAX_JSON_BYTES);
					}
					byte[] errorBytes = IoUtils.readAllBytesLimited(in, 4096);
					String snippet = new String(errorBytes, StandardCharsets.UTF_8).replaceAll("[\\r\\n\\t]+", " ").trim();
					if (snippet.length() > 180) {
						snippet = snippet.substring(0, 180) + "...";
					}
					AutoUpgradeException failure = new AutoUpgradeException(
						"remote.reason.http_error",
						label + " -> HTTP " + status + (snippet.isEmpty() ? "" : ": " + snippet),
						isRetryableStatus(status)
					);
					if (!isRetryableStatus(status) || attempt == MAX_ATTEMPTS) {
						throw failure;
					}
					long retryAfterMs = retryAfterMillis(response);
					sleep(retryAfterMs > 0 ? retryAfterMs : 500L * attempt);
				}
			} catch (IOException e) {
				if (attempt == MAX_ATTEMPTS) {
					throw new AutoUpgradeException("remote.reason.network_error", label + ": " + e.getClass().getSimpleName(), true);
				}
				sleepBackoff(attempt);
			}
		}
		throw new AutoUpgradeException("remote.reason.network_error", label + ": retries exhausted", true);
	}

	private HttpResponse<InputStream> sendWithRedirects(URI uri, String method, byte[] body, Duration timeout, String accept, int redirectCount) throws IOException, AutoUpgradeException {
		validateHttps(uri);
		HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
			.timeout(timeout)
			.header("User-Agent", userAgent)
			.header("Accept", accept);
		if (body != null) {
			builder.header("Content-Type", "application/json");
		}
		String currentMethod = method;
		byte[] currentBody = body;
		if (body != null) {
			builder.method(method, HttpRequest.BodyPublishers.ofByteArray(body));
		} else {
			builder.method(method, HttpRequest.BodyPublishers.noBody());
		}
		HttpResponse<InputStream> response;
		try {
			response = client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new AutoUpgradeException("remote.reason.network_error", "interrupted", true);
		}
		int status = response.statusCode();
		if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
			response.body().close();
			if (redirectCount >= MAX_REDIRECTS) {
				throw new IOException("Too many redirects");
			}
			Optional<String> location = response.headers().firstValue("Location");
			if (location.isEmpty()) {
				throw new IOException("Redirect without Location header");
			}
			URI next;
			try {
				next = uri.resolve(location.get());
			} catch (IllegalArgumentException e) {
				throw new IOException("Invalid redirect location");
			}
			validateHttps(next);
			if (status == 303 || ((status == 301 || status == 302) && !"GET".equalsIgnoreCase(currentMethod))) {
				currentMethod = "GET";
				currentBody = null;
			}
			return sendWithRedirects(next, currentMethod, currentBody, timeout, accept, redirectCount + 1);
		}
		return response;
	}

	private static void validateHttps(URI uri) throws AutoUpgradeException {
		ManifestValidator.requireHttpsUrl(uri.toString());
	}

	private static boolean isRetryableStatus(int status) {
		return status == 408 || status == 425 || status == 429 || status == 500 || status == 502 || status == 503 || status == 504;
	}

	private static long retryAfterMillis(HttpResponse<?> response) {
		Optional<String> header = response.headers().firstValue("Retry-After");
		if (header.isEmpty()) {
			return -1;
		}
		try {
			long seconds = Long.parseLong(header.get().trim());
			if (seconds < 0) {
				return -1;
			}
			return Math.min(seconds, 10L) * 1000L;
		} catch (NumberFormatException e) {
			return -1;
		}
	}

	private static void sleepBackoff(int attempt) {
		sleep(400L * attempt);
	}

	private static void sleep(long millis) {
		try {
			Thread.sleep(millis);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private static void deleteQuietly(Path path) {
		try {
			Files.deleteIfExists(path);
		} catch (IOException ignored) {
		}
	}

	private static void requireSafeId(String id, String label) throws AutoUpgradeException {
		if (id == null || !SAFE_ID.matcher(id).matches()) {
			throw new AutoUpgradeException("remote.reason.invalid_response", "invalid " + label);
		}
	}

	private static String encodeQuery(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
	}

	public static List<ModrinthModels.VersionInfo> parseVersionList(byte[] json) throws AutoUpgradeException {
		try {
			ModrinthModels.VersionInfo[] versions = API_GSON.fromJson(new String(json, StandardCharsets.UTF_8), ModrinthModels.VersionInfo[].class);
			if (versions == null) {
				throw new AutoUpgradeException("remote.reason.invalid_response", "null version list");
			}
			List<ModrinthModels.VersionInfo> result = new ArrayList<>();
			for (ModrinthModels.VersionInfo version : versions) {
				if (version != null) {
					result.add(version);
				}
			}
			return result;
		} catch (JsonParseException e) {
			throw new AutoUpgradeException("remote.reason.invalid_response", "version list");
		}
	}

	public static ModrinthModels.VersionInfo parseVersion(byte[] json) throws AutoUpgradeException {
		try {
			ModrinthModels.VersionInfo version = API_GSON.fromJson(new String(json, StandardCharsets.UTF_8), ModrinthModels.VersionInfo.class);
			if (version == null || version.id == null) {
				throw new AutoUpgradeException("remote.reason.invalid_response", "version");
			}
			return version;
		} catch (JsonParseException e) {
			throw new AutoUpgradeException("remote.reason.invalid_response", "version");
		}
	}

	private static final class RetryableDownload extends RuntimeException {
		private final AutoUpgradeException error;

		private RetryableDownload(AutoUpgradeException error) {
			super(error.getMessage());
			this.error = error;
		}
	}
}
