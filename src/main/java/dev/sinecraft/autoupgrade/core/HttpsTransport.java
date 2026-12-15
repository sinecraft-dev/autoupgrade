package dev.sinecraft.autoupgrade.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

final class HttpsTransport {
	private static final int MAX_ATTEMPTS = 3;
	private static final int MAX_REDIRECTS = 3;
	private static final long MAX_DOWNLOAD_BYTES = AutoUpgradeConstants.MAX_DOWNLOAD_BYTES;

	private final String userAgent;
	private final HttpClient client;

	HttpsTransport(String userAgent) {
		this.userAgent = userAgent;
		this.client = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(12))
			.followRedirects(HttpClient.Redirect.NEVER)
			.version(HttpClient.Version.HTTP_1_1)
			.build();
	}

	byte[] requestJson(String method, String url, byte[] body, Map<String, String> headers, Duration timeout, long maxBytes) throws AutoUpgradeException {
		URI uri;
		try {
			uri = URI.create(url);
		} catch (IllegalArgumentException e) {
			throw new AutoUpgradeException("remote.reason.http_error", "invalid request URI");
		}
		String label = method + " " + safeLabel(uri);
		for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
			try {
				HttpResponse<InputStream> response = sendWithRedirects(uri, method, body, timeout, "application/json", headers, 0);
				int status = response.statusCode();
				try (InputStream in = response.body()) {
					if (status == 200) {
						return IoUtils.readAllBytesLimited(in, maxBytes);
					}
					byte[] errorBytes = IoUtils.readAllBytesLimited(in, 4096);
					String snippet = new String(errorBytes, StandardCharsets.UTF_8).replaceAll("[\\r\\n\\t]+", " ").trim();
					if (snippet.length() > 180) {
						snippet = snippet.substring(0, 180) + "...";
					}
					AutoUpgradeException failure = new AutoUpgradeException("remote.reason.http_error", label + " -> HTTP " + status + (snippet.isEmpty() ? "" : ": " + snippet), isRetryableStatus(status));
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

	void download(String url, Map<String, String> headers, Path destination, Long expectedSize, String expectedSha512, String expectedSha256, String expectedSha1, String label) throws AutoUpgradeException {
		URI uri;
		try {
			uri = URI.create(url);
		} catch (IllegalArgumentException e) {
			throw new AutoUpgradeException("remote.reason.invalid_file", String.valueOf(label));
		}
		Path target = destination.toAbsolutePath().normalize();
		AutoUpgradeException lastError = null;
		for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
			try {
				Files.createDirectories(target.getParent());
				Files.deleteIfExists(target);
				downloadOnce(uri, headers, target, label);
				HashUtils.Hashes actual = HashUtils.hash(target);
				if (expectedSize != null && expectedSize > 0 && actual.size() != expectedSize) {
					throw new RetryableDownload(new AutoUpgradeException("remote.reason.size_mismatch", label + " (expected " + expectedSize + ", got " + actual.size() + ")"));
				}
				if (expectedSha512 != null && !HashUtils.verifyHex(expectedSha512, actual.sha512())) {
					throw new RetryableDownload(new AutoUpgradeException("remote.reason.hash_mismatch", label + " SHA-512"));
				}
				if (expectedSha256 != null && !HashUtils.verifyHex(expectedSha256, actual.sha256())) {
					throw new RetryableDownload(new AutoUpgradeException("remote.reason.hash_mismatch", label + " SHA-256"));
				}
				if (expectedSha1 != null && !HashUtils.verifyHex(expectedSha1, actual.sha1())) {
					throw new RetryableDownload(new AutoUpgradeException("remote.reason.hash_mismatch", label + " SHA-1"));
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
		throw lastError != null ? lastError : new AutoUpgradeException("remote.reason.download_failed", String.valueOf(label));
	}

	private void downloadOnce(URI uri, Map<String, String> headers, Path target, String label) throws IOException, AutoUpgradeException {
		HttpResponse<InputStream> response = sendWithRedirects(uri, "GET", null, Duration.ofMinutes(5), "application/octet-stream", headers, 0);
		int status = response.statusCode();
		try (InputStream in = response.body()) {
			if (status != 200) {
				if (isRetryableStatus(status)) {
					throw new RetryableDownload(new AutoUpgradeException("remote.reason.download_failed", label + " (HTTP " + status + ")", true));
				}
				throw new AutoUpgradeException("remote.reason.download_failed", label + " (HTTP " + status + ")");
			}
			try (OutputStream out = Files.newOutputStream(target, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
				byte[] buffer = new byte[65536];
				long total = 0;
				int read;
				while ((read = in.read(buffer)) != -1) {
					total += read;
					if (total > MAX_DOWNLOAD_BYTES) {
						throw new AutoUpgradeException("remote.reason.file_too_large", label);
					}
					out.write(buffer, 0, read);
				}
			}
		}
	}

	private HttpResponse<InputStream> sendWithRedirects(URI uri, String method, byte[] body, Duration timeout, String accept, Map<String, String> headers, int redirectCount) throws IOException, AutoUpgradeException {
		validateHttps(uri);
		HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
			.timeout(timeout)
			.header("User-Agent", userAgent)
			.header("Accept", accept);
		if (headers != null) {
			for (Map.Entry<String, String> header : headers.entrySet()) {
				if (header.getKey() != null && header.getValue() != null && !header.getKey().equalsIgnoreCase("User-Agent") && !header.getKey().equalsIgnoreCase("Accept")) {
					builder.header(header.getKey(), header.getValue());
				}
			}
		}
		if (body != null) {
			builder.header("Content-Type", "application/json");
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
			Map<String, String> nextHeaders = sameHost(uri, next) ? headers : withoutSensitiveHeaders(headers);
			String nextMethod = method;
			byte[] nextBody = body;
			if (status == 303 || ((status == 301 || status == 302) && !"GET".equalsIgnoreCase(method))) {
				nextMethod = "GET";
				nextBody = null;
			}
			return sendWithRedirects(next, nextMethod, nextBody, timeout, accept, nextHeaders, redirectCount + 1);
		}
		return response;
	}

	private static Map<String, String> withoutSensitiveHeaders(Map<String, String> headers) {
		if (headers == null || headers.isEmpty()) {
			return Map.of();
		}
		Map<String, String> filtered = new LinkedHashMap<>();
		for (Map.Entry<String, String> header : headers.entrySet()) {
			String key = header.getKey() == null ? "" : header.getKey().toLowerCase(java.util.Locale.ROOT);
			if (key.equals("authorization") || key.equals("x-api-key") || key.equals("cookie")) {
				continue;
			}
			filtered.put(header.getKey(), header.getValue());
		}
		return filtered;
	}

	private static boolean sameHost(URI left, URI right) {
		return left.getHost() != null && left.getHost().equalsIgnoreCase(right.getHost());
	}

	private static void validateHttps(URI uri) throws AutoUpgradeException {
		ManifestValidator.requireHttpsUrl(uri.toString());
	}

	private static String safeLabel(URI uri) {
		String path = uri.getRawPath() == null ? "" : uri.getRawPath();
		return path.length() > 120 ? path.substring(0, 120) + "..." : path;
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

	private static final class RetryableDownload extends RuntimeException {
		private final AutoUpgradeException error;

		private RetryableDownload(AutoUpgradeException error) {
			super(error.getMessage());
			this.error = error;
		}
	}
}
