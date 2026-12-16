package dev.sinecraft.autoupgrade.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AutoModpackCompatTest {
	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-16T00:00:00Z"), ZoneOffset.UTC);

	@TempDir
	Path tempDir;

	private static GameContext context(Path dir) {
		return new GameContext(dir, "fabric", "26.4", "0.20.1", "25", 104, 0, "1.0.0", "test");
	}

	@Test
	void publishesServesAndSyncsPack() throws Exception {
		Path serverDir = Files.createDirectory(tempDir.resolve("server"));
		Path clientDir = Files.createDirectory(tempDir.resolve("client"));
		write(serverDir.resolve("mods/a.jar"), "mod-a-v1");
		write(serverDir.resolve("config/test.toml"), "option = true");
		GameContext serverContext = context(serverDir);
		GameContext clientContext = context(clientDir);

		AutoUpgradeServerConfig serverConfig = new AutoUpgradeServerConfig();
		serverConfig.modpackName = "Test Pack";
		AutoModpackPackPublisher publisher = new AutoModpackPackPublisher(serverContext, CLOCK);
		AutoModpackPackPublisher.PublishResult first = publisher.publish(serverConfig);
		assertTrue(first.changed());
		assertEquals(2, first.added());
		assertEquals(0, first.changedFiles());
		assertEquals(0, first.removed());
		assertEquals("Test Pack", first.head().policy.modpackName);
		assertEquals("26.4", first.head().policy.mcVersion);
		assertEquals("fabric", first.head().policy.loader);
		String aSha1 = HashUtils.sha1(serverDir.resolve("mods/a.jar"));
		assertTrue(Files.isRegularFile(AutoModpackPackPublisher.objectsDir(serverContext).resolve(aSha1)));
		Path policyObject = AutoModpackPackPublisher.objectsDir(serverContext).resolve(first.head().policySha1);
		assertTrue(Files.isRegularFile(policyObject));
		assertEquals(first.head().policySha1, HashUtils.sha1(policyObject));

		AutoModpackPackPublisher.PublishResult unchanged = publisher.publish(serverConfig);
		assertFalse(unchanged.changed());

		AutoModpackHttpHost host = new AutoModpackHttpHost(first.hostDir(), "127.0.0.1", 0, "");
		host.start();
		try {
			HttpClient http = HttpClient.newHttpClient();
			String base = host.baseUrl();
			HttpResponse<String> headResponse = http.send(HttpRequest.newBuilder(URI.create(base + "/head")).GET().build(), HttpResponse.BodyHandlers.ofString());
			assertEquals(200, headResponse.statusCode());
			String etag = headResponse.headers().firstValue("ETag").orElse("");
			assertFalse(etag.isBlank());
			assertTrue(headResponse.body().contains("\"contentToken\":\"" + first.head().contentToken + "\""));

			HttpResponse<String> notModified = http.send(HttpRequest.newBuilder(URI.create(base + "/head")).header("If-None-Match", etag).GET().build(), HttpResponse.BodyHandlers.ofString());
			assertEquals(304, notModified.statusCode());

			HttpResponse<byte[]> ranged = http.send(HttpRequest.newBuilder(URI.create(base + "/objects/" + aSha1)).header("Range", "bytes=0-3").GET().build(), HttpResponse.BodyHandlers.ofByteArray());
			assertEquals(206, ranged.statusCode());
			assertEquals("bytes 0-3/8", ranged.headers().firstValue("Content-Range").orElse(""));
			assertArrayEquals("mod-".getBytes(StandardCharsets.UTF_8), ranged.body());

			HttpResponse<String> missing = http.send(HttpRequest.newBuilder(URI.create(base + "/objects/0000000000000000000000000000000000000000")).GET().build(), HttpResponse.BodyHandlers.ofString());
			assertEquals(404, missing.statusCode());
			HttpResponse<String> traversal = http.send(HttpRequest.newBuilder(URI.create(base + "/objects/..%2fhead")).GET().build(), HttpResponse.BodyHandlers.ofString());
			assertEquals(404, traversal.statusCode());

			AutoModpackSyncClient client = new AutoModpackSyncClient(clientContext, CLOCK);
			AutoModpackSyncClient.SyncOffer offer = client.check(base, "");
			assertFalse(offer.unchanged);
			assertEquals(2, offer.toInstall);
			assertEquals(0, offer.toUpdate);
			assertEquals(0, offer.toRemove);
			assertEquals(List.of("main"), offer.selectedGroups);

			AutoUpgradeConfig config = new AutoUpgradeConfig();
			OperationReport report = client.apply(offer, config, "");
			assertEquals(OperationReport.STATUS_SUCCESS, report.status);
			assertEquals(2, report.installed.size());
			assertEquals("mod-a-v1", Files.readString(clientDir.resolve("mods/a.jar")));
			assertEquals("option = true", Files.readString(clientDir.resolve("config/test.toml")));

			AutoModpackSyncClient.SyncOffer second = client.check(base, "");
			assertTrue(second.unchanged);
			assertFalse(second.hasChanges());
			assertEquals(2, second.upToDate);

			write(serverDir.resolve("mods/a.jar"), "mod-a-v2");
			Files.delete(serverDir.resolve("config/test.toml"));
			write(serverDir.resolve("mods/b.jar"), "mod-b");
			AutoModpackPackPublisher.PublishResult secondPublish = publisher.publish(serverConfig);
			assertTrue(secondPublish.changed());
			assertEquals(1, secondPublish.added());
			assertEquals(1, secondPublish.changedFiles());
			assertEquals(1, secondPublish.removed());
			assertEquals(2, secondPublish.head().journalHead);
			List<String> journalLines = Files.readAllLines(first.hostDir().resolve("journal"));
			assertEquals(2, journalLines.size());
			assertTrue(journalLines.get(1).contains("mods/a.jar"));
			AutoModpackManifest.Head latest = AutoModpackPackPublisher.readHead(first.hostDir());
			assertNotNull(latest);
			boolean removedMarked = latest.ownershipLedger.entries.stream()
				.anyMatch(entry -> "config/test.toml".equals(entry.logicalPath) && "REMOVED".equals(entry.currentStatus));
			assertTrue(removedMarked);

			AutoModpackSyncClient.SyncOffer third = client.check(base, "");
			assertEquals(1, third.toUpdate);
			assertEquals(1, third.toInstall);
			assertEquals(1, third.toRemove);
			OperationReport updateReport = client.apply(third, config, "");
			assertEquals(OperationReport.STATUS_SUCCESS, updateReport.status);
			assertEquals("mod-a-v2", Files.readString(clientDir.resolve("mods/a.jar")));
			assertEquals("mod-b", Files.readString(clientDir.resolve("mods/b.jar")));
			assertFalse(Files.exists(clientDir.resolve("config/test.toml")));

			AutoModpackSyncClient.SyncOffer fourth = client.check(base, "");
			assertTrue(fourth.unchanged);
		} finally {
			host.stop();
		}
	}

	@Test
	void requiresBearerTokenWhenConfigured() throws Exception {
		Path serverDir = Files.createDirectory(tempDir.resolve("server-auth"));
		write(serverDir.resolve("mods/a.jar"), "secret-mod");
		GameContext serverContext = context(serverDir);
		AutoUpgradeServerConfig serverConfig = new AutoUpgradeServerConfig();
		AutoModpackPackPublisher.PublishResult published = new AutoModpackPackPublisher(serverContext, CLOCK).publish(serverConfig);
		AutoModpackHttpHost host = new AutoModpackHttpHost(published.hostDir(), "127.0.0.1", 0, "s3cret");
		host.start();
		try {
			HttpClient http = HttpClient.newHttpClient();
			HttpResponse<String> anonymous = http.send(HttpRequest.newBuilder(URI.create(host.baseUrl() + "/head")).GET().build(), HttpResponse.BodyHandlers.ofString());
			assertEquals(401, anonymous.statusCode());
			HttpResponse<String> authorized = http.send(HttpRequest.newBuilder(URI.create(host.baseUrl() + "/head")).header("Authorization", "Bearer s3cret").GET().build(), HttpResponse.BodyHandlers.ofString());
			assertEquals(200, authorized.statusCode());

			Path clientDir = Files.createDirectory(tempDir.resolve("client-auth"));
			AutoModpackSyncClient client = new AutoModpackSyncClient(context(clientDir), CLOCK);
			assertThrows(AutoUpgradeException.class, () -> client.check(host.baseUrl(), ""));
			AutoModpackSyncClient.SyncOffer offer = client.check(host.baseUrl(), "s3cret");
			assertEquals(1, offer.toInstall);
		} finally {
			host.stop();
		}
	}

	@Test
	void rejectsUnsafeLogicalPathsFromManifest() throws Exception {
		Path clientDir = Files.createDirectory(tempDir.resolve("client-unsafe"));
		AutoModpackManifest.Head head = new AutoModpackManifest.Head();
		head.contentToken = "0123456789012345678901234567890123456789";
		head.policySha1 = "0123456789012345678901234567890123456789";
		head.policy = new AutoModpackManifest.Policy();
		head.policy.loader = "fabric";
		head.policy.mcVersion = "26.4";
		AutoModpackManifest.Group group = new AutoModpackManifest.Group();
		AutoModpackManifest.PackFile file = new AutoModpackManifest.PackFile();
		file.size = "4";
		file.sha1 = "0123456789012345678901234567890123456789";
		group.files.put("../outside.jar", file);
		head.policy.groups.put("main", group);

		Path root = Files.createDirectories(tempDir.resolve("manifest-server"));
		Files.writeString(root.resolve("head"), JsonSupport.COMPACT_GSON.toJson(head));
		AutoModpackHttpHost host = new AutoModpackHttpHost(root, "127.0.0.1", 0, "");
		host.start();
		try {
			AutoModpackSyncClient client = new AutoModpackSyncClient(context(clientDir), CLOCK);
			assertThrows(AutoUpgradeException.class, () -> client.check(host.baseUrl(), ""));
			assertFalse(Files.exists(tempDir.getParent().resolve("outside.jar")));
		} finally {
			host.stop();
		}
	}

	@Test
	void serverRuntimePublishesAndServesOnConfiguredPort() throws Exception {
		Path serverDir = Files.createDirectory(tempDir.resolve("server-runtime"));
		write(serverDir.resolve("mods/runtime.jar"), "runtime-mod");
		GameContext serverContext = context(serverDir);
		AutoUpgradeServerConfig serverConfig = new AutoUpgradeServerConfig();
		serverConfig.bindAddress = "127.0.0.1";
		serverConfig.port = 0;
		serverConfig.modpackName = "Runtime Pack";
		AutoUpgradeServerConfig.save(serverDir.resolve("config/autoupgrade-server.json"), serverConfig);
		AutoUpgradeServerRuntime.start(serverContext);
		try {
			String base = AutoUpgradeServerRuntime.baseUrl();
			assertFalse(base.isBlank());
			HttpClient http = HttpClient.newHttpClient();
			HttpResponse<String> head = http.send(HttpRequest.newBuilder(URI.create(base + "/head")).GET().build(), HttpResponse.BodyHandlers.ofString());
			assertEquals(200, head.statusCode());
			assertTrue(head.body().contains("Runtime Pack"));
			AutoModpackSyncClient.SyncOffer offer = new AutoModpackSyncClient(context(Files.createDirectory(tempDir.resolve("client-runtime"))), CLOCK).check(base, "");
			assertEquals(1, offer.toInstall);
		} finally {
			AutoUpgradeServerRuntime.stop();
		}
	}

	private static void write(Path file, String content) throws IOException {
		Files.createDirectories(file.getParent());
		Files.writeString(file, content, StandardCharsets.UTF_8);
	}
}
