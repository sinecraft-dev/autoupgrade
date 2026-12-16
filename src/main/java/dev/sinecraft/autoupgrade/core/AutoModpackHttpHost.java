package dev.sinecraft.autoupgrade.core;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Serves the AutoModpack v5 HTTP contract: GET/HEAD /head, /journal and /objects/&lt;sha1&gt;,
 * with ETag/If-None-Match and single-range resume support.
 */
public final class AutoModpackHttpHost {
	private static final Logger LOGGER = Logger.getLogger("autoupgrade");
	private static final Pattern SHA1 = Pattern.compile("[0-9a-f]{40}");
	private static final int MAX_THREADS = 4;

	private final Path hostDir;
	private final String bindAddress;
	private final int requestedPort;
	private final String bearerToken;
	private HttpServer server;
	private ExecutorService executor;

	public AutoModpackHttpHost(Path hostDir, String bindAddress, int port, String bearerToken) {
		this.hostDir = hostDir.toAbsolutePath().normalize();
		this.bindAddress = bindAddress == null || bindAddress.isBlank() ? AutoUpgradeServerConfig.DEFAULT_BIND_ADDRESS : bindAddress;
		this.requestedPort = port;
		this.bearerToken = bearerToken == null ? "" : bearerToken;
	}

	public synchronized void start() throws AutoUpgradeException {
		if (server != null) {
			return;
		}
		try {
			server = HttpServer.create(new InetSocketAddress(bindAddress, requestedPort), 0);
			server.createContext("/", new Handler());
			executor = Executors.newFixedThreadPool(MAX_THREADS, runnable -> {
				Thread thread = new Thread(runnable, "autoupgrade-modpack-http");
				thread.setDaemon(true);
				return thread;
			});
			server.setExecutor(executor);
			server.start();
		} catch (IOException | RuntimeException e) {
			stop();
			throw new AutoUpgradeException("server.error.bind", IoUtils.safeDetail(e), e);
		}
	}

	public synchronized void stop() {
		if (server != null) {
			try {
				server.stop(0);
			} catch (RuntimeException ignored) {
			}
			server = null;
		}
		if (executor != null) {
			executor.shutdownNow();
			executor = null;
		}
	}

	public int port() {
		return server == null ? requestedPort : server.getAddress().getPort();
	}

	public String baseUrl() {
		String host = bindAddress;
		if ("0.0.0.0".equals(host) || "::".equals(host) || "".equals(host)) {
			host = "127.0.0.1";
		}
		return "http://" + (host.contains(":") ? "[" + host + "]" : host) + ":" + port();
	}

	private final class Handler implements HttpHandler {
		@Override
		public void handle(HttpExchange exchange) throws IOException {
			try {
				String method = exchange.getRequestMethod() == null ? "" : exchange.getRequestMethod().toUpperCase(Locale.ROOT);
				if (!"GET".equals(method) && !"HEAD".equals(method)) {
					exchange.getResponseHeaders().set("Allow", "GET, HEAD");
					sendEmpty(exchange, 405);
					return;
				}
				if (!authorized(exchange)) {
					exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
					sendEmpty(exchange, 401);
					return;
				}
				String path = exchange.getRequestURI() == null ? "" : exchange.getRequestURI().getPath();
				if (AutoModpackManifest.HEAD_ROUTE.equals(path)) {
					serveFile(exchange, hostDir.resolve("head"), "application/json", "file", method.equals("HEAD"));
					return;
				}
				if (AutoModpackManifest.JOURNAL_ROUTE.equals(path)) {
					serveFile(exchange, hostDir.resolve("journal"), "application/json", "file", method.equals("HEAD"));
					return;
				}
				if (path.startsWith(AutoModpackManifest.OBJECTS_ROUTE)) {
					String id = path.substring(AutoModpackManifest.OBJECTS_ROUTE.length());
					if (!SHA1.matcher(id).matches()) {
						sendEmpty(exchange, 404);
						return;
					}
					serveFile(exchange, hostDir.resolve("objects").resolve(id), "application/octet-stream", id, method.equals("HEAD"));
					return;
				}
				sendEmpty(exchange, 404);
			} catch (RuntimeException e) {
				LOGGER.log(Level.FINE, "AutoModpack HTTP request failed ({0})", e.getClass().getSimpleName());
			} finally {
				exchange.close();
			}
		}
	}

	private boolean authorized(HttpExchange exchange) {
		if (bearerToken.isEmpty()) {
			return true;
		}
		String header = exchange.getRequestHeaders().getFirst("Authorization");
		if (header == null || !header.startsWith("Bearer ")) {
			return false;
		}
		byte[] expected = bearerToken.getBytes(StandardCharsets.UTF_8);
		byte[] actual = header.substring("Bearer ".length()).getBytes(StandardCharsets.UTF_8);
		return MessageDigest.isEqual(expected, actual);
	}

	private void serveFile(HttpExchange exchange, Path file, String contentType, String etagSeed, boolean headOnly) throws IOException {
		if (!Files.isRegularFile(file) || Files.isSymbolicLink(file) || !file.toAbsolutePath().normalize().startsWith(hostDir)) {
			sendEmpty(exchange, 404);
			return;
		}
		long length;
		try {
			length = Files.size(file);
		} catch (IOException e) {
			sendEmpty(exchange, 404);
			return;
		}
		String etag = "\"" + etagSeed + "\"";
		Headers response = exchange.getResponseHeaders();
		response.set("ETag", etag);
		response.set("Accept-Ranges", "bytes");
		response.set("Content-Type", contentType);
		response.set("Cache-Control", "no-cache");
		String ifNoneMatch = exchange.getRequestHeaders().getFirst("If-None-Match");
		if (ifNoneMatch != null && matchesEtag(ifNoneMatch, etag)) {
			exchange.sendResponseHeaders(304, -1);
			return;
		}
		long start = 0;
		long end = length - 1;
		String range = exchange.getRequestHeaders().getFirst("Range");
		int status = 200;
		if (range != null && !range.isBlank()) {
			long[] parsed = parseRange(range, length);
			if (parsed == null) {
				response.set("Content-Range", "bytes */" + length);
				sendEmpty(exchange, 416);
				return;
			}
			start = parsed[0];
			end = parsed[1];
			status = 206;
			response.set("Content-Range", "bytes " + start + "-" + end + "/" + length);
		}
		long responseLength = end >= start ? end - start + 1 : 0;
		if (headOnly) {
			response.set("Content-Length", Long.toString(responseLength));
			exchange.sendResponseHeaders(status, -1);
			return;
		}
		exchange.sendResponseHeaders(status, responseLength);
		try (InputStream in = Files.newInputStream(file); OutputStream out = exchange.getResponseBody()) {
			skipFully(in, start);
			copyRange(in, out, responseLength);
		}
	}

	private static boolean matchesEtag(String header, String etag) {
		for (String part : header.split(",")) {
			String candidate = part.trim();
			if (candidate.startsWith("W/")) {
				candidate = candidate.substring(2);
			}
			if ("*".equals(candidate) || candidate.equals(etag)) {
				return true;
			}
		}
		return false;
	}

	private static long[] parseRange(String header, long length) {
		if (!header.startsWith("bytes=")) {
			return null;
		}
		String spec = header.substring("bytes=".length()).trim();
		if (spec.contains(",")) {
			return null;
		}
		int dash = spec.indexOf('-');
		if (dash < 0) {
			return null;
		}
		String left = spec.substring(0, dash).trim();
		String right = spec.substring(dash + 1).trim();
		if (length <= 0) {
			return null;
		}
		long start;
		long end;
		try {
			if (left.isEmpty()) {
				long suffix = Long.parseLong(right);
				if (suffix <= 0) {
					return null;
				}
				start = Math.max(0, length - suffix);
				end = length - 1;
			} else {
				start = Long.parseLong(left);
				end = right.isEmpty() ? length - 1 : Long.parseLong(right);
				if (start < 0 || start >= length || end < start) {
					return null;
				}
				end = Math.min(end, length - 1);
			}
		} catch (NumberFormatException e) {
			return null;
		}
		return new long[]{start, end};
	}

	private static void skipFully(InputStream in, long bytes) throws IOException {
		long remaining = bytes;
		while (remaining > 0) {
			long skipped = in.skip(remaining);
			if (skipped <= 0) {
				if (in.read() == -1) {
					return;
				}
				remaining--;
			} else {
				remaining -= skipped;
			}
		}
	}

	private static void copyRange(InputStream in, OutputStream out, long bytes) throws IOException {
		byte[] buffer = new byte[65536];
		long remaining = bytes;
		while (remaining > 0) {
			int read = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
			if (read == -1) {
				return;
			}
			out.write(buffer, 0, read);
			remaining -= read;
		}
	}

	private static void sendEmpty(HttpExchange exchange, int status) throws IOException {
		exchange.sendResponseHeaders(status, -1);
	}
}
