package dev.sinecraft.autoupgrade.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BundleRoundTripTest {
	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-15T12:00:00Z"), ZoneOffset.UTC);

	@TempDir
	Path temp;

	private static BundleManifest readManifest(Path zipPath) throws IOException {
		try (ZipFile zip = new ZipFile(zipPath.toFile())) {
			ZipEntry entry = zip.getEntry("manifest.json");
			assertNotNull(entry);
			try (var in = zip.getInputStream(entry)) {
				return JsonSupport.GSON.fromJson(new String(in.readAllBytes(), StandardCharsets.UTF_8), BundleManifest.class);
			}
		}
	}

	private static ManifestEntry entry(BundleManifest manifest, String kind, String pathOrName) {
		for (ManifestEntry entry : manifest.entries) {
			if (kind.equals(entry.kind) && (pathOrName.equals(entry.path) || pathOrName.equals(entry.name))) {
				return entry;
			}
		}
		return null;
	}

	private static List<ReportItem> byPath(List<ReportItem> items, String path) {
		List<ReportItem> result = new ArrayList<>();
		for (ReportItem item : items) {
			if (path.equals(item.path)) {
				result.add(item);
			}
		}
		return result;
	}

	private static ReportItem byPathSingle(List<ReportItem> items, String path) {
		List<ReportItem> found = byPath(items, path);
		assertEquals(1, found.size(), "expected one report item for " + path + " in " + items);
		return found.get(0);
	}

	private static String readText(Path path) throws IOException {
		return Files.readString(path, StandardCharsets.UTF_8);
	}

	@Test
	void exportStoresRemoteReferencesAndLocalBlobsWithSafetyExclusions() throws Exception {
		Path gameDir = temp.resolve("export-game");
		GameContext context = TestFixtures.context(gameDir);
		FakeModrinthApi api = new FakeModrinthApi();

		byte[] knownMod = TestFixtures.createFabricModJar(gameDir.resolve("mods/KnownMod.jar"), "knownmod", "1.0.0", "~26.4", ">=0.20.1", ">=25");
		TestFixtures.createFabricModJar(gameDir.resolve("mods/Unknown.jar"), "unknownmod", "1.0.0", "~26.4", ">=0.20.1", ">=25");
		TestFixtures.createFabricModJar(gameDir.resolve("mods/autoupgrade-1.0.0.jar"), "autoupgrade", "1.0.0", "~26.4", ">=0.20.1", ">=25");
		byte[] knownPack = TestFixtures.createResourcePackZip(gameDir.resolve("resourcepacks/KnownPack.zip"), "{\"pack_format\":104,\"description\":\"known\"}");
		TestFixtures.createResourcePackZip(gameDir.resolve("resourcepacks/UnknownPack.zip"), "{\"pack_format\":104,\"description\":\"unknown\"}");
		TestFixtures.createResourcePackZip(gameDir.resolve("resourcepacks/FolderPack.zip"), "{\"pack_format\":104,\"description\":\"folder\"}");
		TestFixtures.write(gameDir.resolve("resourcepacks/FolderPack/pack.mcmeta"), "{\"pack\":{\"pack_format\":104}}");
		TestFixtures.writeZip(gameDir.resolve("shaderpacks/UnknownShader.zip"), "shaders/test.glsl", "// shader".getBytes(StandardCharsets.UTF_8));
		TestFixtures.write(gameDir.resolve("saves/World/level.dat"), "world-data");
		TestFixtures.write(gameDir.resolve("saves/World/session.lock"), "locked");
		TestFixtures.write(gameDir.resolve("config/mymod.toml"), "old-config");
		TestFixtures.write(gameDir.resolve("config/autoupgrade.json"), "{\"autoCheckOnStartup\":false}");
		TestFixtures.write(gameDir.resolve("config/iris.properties"), "shaderPack=UnknownShader.zip\n");
		TestFixtures.write(gameDir.resolve("options.txt"), "resourcePacks:[\"vanilla\"]\n");
		TestFixtures.write(gameDir.resolve("servers.dat"), "servers");
		TestFixtures.write(gameDir.resolve("logs/latest.log"), "secret log");
		TestFixtures.write(gameDir.resolve("crash-reports/crash.txt"), "crash");
		TestFixtures.write(gameDir.resolve("autoupgrade/old-bundle.zip"), "not included");
		TestFixtures.write(gameDir.resolve("autoupgrade/staging/temp.tmp"), "not included");

		api.addProject("knownproj", "mod", "Known Mod");
		api.addVersion("knownproj", "knownv1", "1.0.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "KnownMod.jar", knownMod);
		api.addProject("knownpack", "resourcepack", "Known Pack");
		api.addVersion("knownpack", "knownp1", "1.0.0", "release", "2026-01-01T00:00:00Z", List.of("minecraft"), List.of("26.4"), "KnownPack.zip", knownPack);

		AutoUpgradeEngine engine = new AutoUpgradeEngine(context, api, CLOCK);
		BundleExporter.ExportOutcome outcome = engine.exportBundle(new AutoUpgradeConfig());
		assertTrue(outcome.bundlePath().startsWith(gameDir.resolve("autoupgrade/bundles")));
		assertTrue(Files.isRegularFile(outcome.bundlePath()));
		assertEquals("export", outcome.report().operation);
		assertTrue(outcome.report().notes.stream().anyMatch(note -> "report.note.skipped_self_mod".equals(note.reasonKey)));

		BundleManifest manifest = readManifest(outcome.bundlePath());
		assertEquals(1, manifest.format);
		assertEquals("26.4", manifest.source.minecraft);
		assertEquals("fabric", manifest.source.loader);
		assertEquals("0.20.1", manifest.source.loaderVersion);
		assertEquals("25", manifest.source.java);

		ManifestEntry known = entry(manifest, "mod", "mods/KnownMod.jar");
		assertNotNull(known);
		assertEquals("modrinth", known.source);
		assertEquals("knownproj", known.modrinth.projectId);
		assertEquals("knownv1", known.modrinth.versionId);
		assertEquals("1.0.0", known.modrinth.modVersion);
		assertEquals("KnownMod.jar", known.modrinth.filename);
		assertTrue(known.modrinth.downloadUrl.startsWith("https://"));
		assertEquals(40, known.sha1.length());
		assertEquals(128, known.sha512.length());

		ManifestEntry knownR = entry(manifest, "resourcepack", "resourcepacks/KnownPack.zip");
		assertNotNull(knownR);
		assertEquals("modrinth", knownR.source);
		assertEquals("knownpack", knownR.modrinth.projectId);

		ManifestEntry unknown = entry(manifest, "mod", "mods/Unknown.jar");
		assertNotNull(unknown);
		assertEquals("local", unknown.source);
		assertTrue(unknown.blob.startsWith("blobs/"));
		assertNull(entry(manifest, "mod", "mods/autoupgrade-1.0.0.jar"));
		assertEquals("local", entry(manifest, "resourcepack", "resourcepacks/UnknownPack.zip").source);
		assertEquals("local", entry(manifest, "shader", "shaderpacks/UnknownShader.zip").source);
		assertNotNull(entry(manifest, "resourcepack", "resourcepacks/FolderPack.zip"));
		assertNotNull(entry(manifest, "resourcepack", "resourcepacks/FolderPack/pack.mcmeta"));
		assertEquals("raw", entry(manifest, "resourcepack", "resourcepacks/FolderPack/pack.mcmeta").source);
		assertNotNull(entry(manifest, "save", "saves/World/level.dat"));
		assertNull(entry(manifest, "save", "saves/World/session.lock"));
		assertNotNull(entry(manifest, "config", "config/mymod.toml"));
		assertNull(entry(manifest, "config", "config/autoupgrade.json"));
		assertNotNull(entry(manifest, "options", "options.txt"));
		assertNotNull(entry(manifest, "file", "servers.dat"));
		assertTrue(manifest.entries.stream().noneMatch(e -> e.path.startsWith("logs/") || e.path.startsWith("crash-reports/") || e.path.startsWith("autoupgrade/")));

		try (ZipFile zip = new ZipFile(outcome.bundlePath().toFile())) {
			assertNotNull(zip.getEntry(unknown.blob));
			assertNotNull(zip.getEntry("raw/saves/World/level.dat"));
			assertNull(zip.getEntry("raw/saves/World/session.lock"));
			assertNull(zip.getEntry("raw/config/autoupgrade.json"));
			assertNull(zip.getEntry("raw/logs/latest.log"));
			assertNotNull(zip.getEntry("raw/options.txt"));
			assertNotNull(zip.getEntry("raw/config/mymod.toml"));
			for (ManifestEntry e : manifest.entries) {
				if ("local".equals(e.source)) {
					assertNotNull(zip.getEntry(e.blob), e.blob);
				}
			}
		}
		// The exported bundle must validate on re-read.
		ManifestValidator.validate(manifest);
	}

	@Test
	void exportDegradesToAllLocalBlobsWhenModrinthLookupFails() throws Exception {
		Path gameDir = temp.resolve("degraded-game");
		TestFixtures.createFabricModJar(gameDir.resolve("mods/KnownMod.jar"), "knownmod", "1.0.0", "~26.4", ">=0.20.1", ">=25");
		FakeModrinthApi api = new FakeModrinthApi();
		api.failLookup = true;
		AutoUpgradeEngine engine = new AutoUpgradeEngine(TestFixtures.context(gameDir), api, CLOCK);
		BundleExporter.ExportOutcome outcome = engine.exportBundle(new AutoUpgradeConfig());
		BundleManifest manifest = readManifest(outcome.bundlePath());
		assertEquals(1, manifest.entries.size());
		assertEquals("local", manifest.entries.get(0).source);
		assertTrue(outcome.report().notes.stream().anyMatch(n -> "report.note.modrinth_lookup_failed".equals(n.reasonKey)));
	}

	@Test
	void importAppliesCompatibilityRulesDependenciesBackupsAndReport() throws Exception {
		Path oldGame = temp.resolve("old-game");
		FakeModrinthApi oldApi = new FakeModrinthApi();

		byte[] remoteOld = TestFixtures.createFabricModJar(oldGame.resolve("mods/RemoteMod.jar"), "remotemod", "1.0.0", "~26.4", ">=0.20.1", ">=25");
		byte[] noCompatOld = TestFixtures.createFabricModJar(oldGame.resolve("mods/NoCompat.jar"), "nocompatmod", "1.0.0", "~26.4", ">=0.20.1", ">=25");
		byte[] localGoodOld = TestFixtures.createFabricModJar(oldGame.resolve("mods/LocalGood.jar"), "localgood", "1.0.0", "~26.4", ">=0.20.1", ">=25");
		byte[] localOldMc = TestFixtures.createFabricModJar(oldGame.resolve("mods/LocalOldMc.jar"), "localoldmc", "1.0.0", "~26.3", ">=0.20.1", ">=25");
		byte[] localMissingMeta = new byte[]{1, 2, 3, 4};
		TestFixtures.writeZip(oldGame.resolve("mods/LocalMissingMeta.jar"), "readme.txt", "no metadata".getBytes(StandardCharsets.UTF_8));
		localMissingMeta = Files.readAllBytes(oldGame.resolve("mods/LocalMissingMeta.jar"));
		TestFixtures.createFabricModJar(oldGame.resolve("mods/LocalConflict.jar"), "remotemod", "0.9.0", "~26.4", ">=0.20.1", ">=25");
		TestFixtures.createFabricModJar(oldGame.resolve("mods/Unknown.jar"), "unknownmod", "1.0.0", "~26.4", ">=0.20.1", ">=25");

		byte[] goodRp = TestFixtures.createResourcePackZip(oldGame.resolve("resourcepacks/GoodRP.zip"), "{\"pack_format\":104,\"description\":\"good\"}");
		byte[] badRp = TestFixtures.createResourcePackZip(oldGame.resolve("resourcepacks/BadRP.zip"), "{\"pack_format\":95,\"description\":\"bad\"}");
		byte[] unverifiableRp = TestFixtures.writeZipAndRead(oldGame.resolve("resourcepacks/UnverifiableRP.zip"), "readme.txt", "no meta".getBytes(StandardCharsets.UTF_8));
		byte[] remoteRpOld = TestFixtures.createResourcePackZip(oldGame.resolve("resourcepacks/RemoteRP.zip"), "{\"pack_format\":104,\"description\":\"remote-old\"}");
		byte[] remoteNoCompatRpOld = TestFixtures.createResourcePackZip(oldGame.resolve("resourcepacks/RemoteNoCompatRP.zip"), "{\"pack_format\":104,\"description\":\"remote-nocompat\"}");
		byte[] localShader = TestFixtures.writeZipAndRead(oldGame.resolve("shaderpacks/LocalShader.zip"), "shaders/test.glsl", "// local shader".getBytes(StandardCharsets.UTF_8));
		byte[] remoteShaderOld = TestFixtures.writeZipAndRead(oldGame.resolve("shaderpacks/RemoteShader.zip"), "shaders/test.glsl", "// remote shader v1".getBytes(StandardCharsets.UTF_8));
		TestFixtures.write(oldGame.resolve("resourcepacks/FolderPack/pack.mcmeta"), "{\"pack\":{\"pack_format\":104}}");

		TestFixtures.write(oldGame.resolve("saves/World/level.dat"), "world-data");
		TestFixtures.write(oldGame.resolve("saves/World/session.lock"), "locked");
		TestFixtures.write(oldGame.resolve("config/mymod.toml"), "old-config");
		TestFixtures.write(oldGame.resolve("config/autoupgrade.json"), "{\"autoCheckOnStartup\":false}");
		TestFixtures.write(oldGame.resolve("config/iris.properties"), "shaderPack=LocalShader.zip\nenabled=true\n");
		TestFixtures.write(oldGame.resolve("options.txt"), """
			version:4770
			resourcePacks:["vanilla","fabric","file/GoodRP.zip","file/BadRP.zip","file/UnverifiableRP.zip","file/RemoteRP.zip","file/RemoteNoCompatRP.zip"]
			incompatibleResourcePacks:["file/BadRP.zip","file/RemoteRP.zip"]
			fov:0.5
			""");

		oldApi.addProject("remoteprj", "mod", "Remote Mod");
		oldApi.addVersion("remoteprj", "r-old", "1.0.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "RemoteMod.jar", remoteOld);
		oldApi.addProject("nocompat", "mod", "No Compat Mod");
		oldApi.addVersion("nocompat", "n-old", "1.0.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "NoCompat.jar", noCompatOld);
		oldApi.addProject("rpprj", "resourcepack", "Remote Pack");
		oldApi.addVersion("rpprj", "rp-old", "1.0.0", "release", "2026-01-01T00:00:00Z", List.of("minecraft"), List.of("26.4"), "RemoteRP.zip", remoteRpOld);
		oldApi.addProject("rpnocompat", "resourcepack", "Remote No Compat Pack");
		oldApi.addVersion("rpnocompat", "rpn-old", "1.0.0", "release", "2026-01-01T00:00:00Z", List.of("minecraft"), List.of("26.4"), "RemoteNoCompatRP.zip", remoteNoCompatRpOld);
		oldApi.addProject("shprpj", "shader", "Remote Shader");
		oldApi.addVersion("shprpj", "sh-old", "1.0.0", "release", "2026-01-01T00:00:00Z", List.of("iris"), List.of("26.4"), "RemoteShader.zip", remoteShaderOld);

		AutoUpgradeEngine oldEngine = new AutoUpgradeEngine(TestFixtures.context(oldGame), oldApi, CLOCK);
		BundleExporter.ExportOutcome exported = oldEngine.exportBundle(new AutoUpgradeConfig());
		BundleManifest exportedManifest = readManifest(exported.bundlePath());
		assertEquals("remoteprj", entry(exportedManifest, "mod", "mods/RemoteMod.jar").modrinth.projectId);

		Path newGame = temp.resolve("new-game");
		TestFixtures.write(newGame.resolve("config/mymod.toml"), "existing-config");
		TestFixtures.write(newGame.resolve("config/autoupgrade.json"), "{\"autoCheckOnStartup\":false,\"autoDownload\":false}");
		TestFixtures.write(newGame.resolve("config/iris.properties"), "shaderPack=Remote.zip\n");
		TestFixtures.write(newGame.resolve("options.txt"), "existing-options\n");
		TestFixtures.writeBytes(newGame.resolve("mods/LocalOldMc.jar"), localOldMc);
		TestFixtures.write(newGame.resolve("mods/existing-unknown.jar"), "keep-me");

		FakeModrinthApi newApi = new FakeModrinthApi();
		byte[] remoteNew = TestFixtures.createFabricModJar(temp.resolve("fixtures/RemoteMod-2.0.jar"), "remotemod", "2.0.0", "~26.4", ">=0.20.1", ">=25");
		byte[] depNew = TestFixtures.createFabricModJar(temp.resolve("fixtures/DepMod-1.5.jar"), "depmod", "1.5.0", "~26.4", ">=0.20.1", ">=25");
		byte[] remoteRpNew = TestFixtures.createResourcePackZip(temp.resolve("fixtures/RemoteRP-2.0.zip"), "{\"pack_format\":104,\"description\":\"remote-new\"}");
		byte[] remoteShaderNew = TestFixtures.writeZipAndRead(temp.resolve("fixtures/RemoteShader-2.0.zip"), "shaders/test.glsl", "// remote shader v2".getBytes(StandardCharsets.UTF_8));

		newApi.addProject("remoteprj", "mod", "Remote Mod");
		var remoteV2 = newApi.addVersion("remoteprj", "r-new", "2.0.0", "release", "2026-06-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "RemoteMod-2.0.jar", remoteNew);
		newApi.addDependency(remoteV2, "depprj", null, "required");
		newApi.addDependency(remoteV2, "optprj", null, "optional");
		newApi.addProject("depprj", "mod", "Dependency Mod");
		newApi.addVersion("depprj", "d-new", "1.5.0", "release", "2026-05-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "DepMod-1.5.jar", depNew);
		newApi.addProject("nocompat", "mod", "No Compat Mod");
		newApi.addVersion("nocompat", "n-262", "2.0.0", "release", "2026-06-01T00:00:00Z", List.of("fabric"), List.of("26.2"), "NoCompat-2.0.jar", remoteNew);
		newApi.addProject("rpprj", "resourcepack", "Remote Pack");
		newApi.addVersion("rpprj", "rp-new", "2.0.0", "release", "2026-06-01T00:00:00Z", List.of("minecraft"), List.of("26.4"), "RemoteRP-2.0.zip", remoteRpNew);
		newApi.addProject("rpnocompat", "resourcepack", "Remote No Compat Pack");
		newApi.addVersion("rpnocompat", "rpn-262", "2.0.0", "release", "2026-06-01T00:00:00Z", List.of("minecraft"), List.of("26.2"), "RemoteNoCompatRP-2.0.zip", remoteRpNew);
		newApi.addProject("shprpj", "shader", "Remote Shader");
		newApi.addVersion("shprpj", "sh-new", "2.0.0", "release", "2026-06-01T00:00:00Z", List.of("iris", "optifine"), List.of("26.4"), "RemoteShader-2.0.zip", remoteShaderNew);

		AutoUpgradeEngine newEngine = new AutoUpgradeEngine(TestFixtures.context(newGame), newApi, CLOCK);
		AutoUpgradeConfig importConfig = new AutoUpgradeConfig();
		OperationReport report = newEngine.importBundle(exported.bundlePath(), importConfig);

		assertEquals("bundle_import", report.operation);
		assertTrue(report.failed.isEmpty(), "no failures expected: " + report.failed.stream().map(i -> i.name + ":" + i.reasonKey + ":" + i.detail).toList());
		assertEquals(OperationReport.STATUS_SUCCESS, report.status);

		// Remote entries: compatible ones updated with required dependency; incompatible ones skipped.
		assertEquals(1, byPath(report.updated, "mods/RemoteMod-2.0.jar").size());
		assertEquals("2.0.0", byPathSingle(report.updated, "mods/RemoteMod-2.0.jar").newVersion);
		assertEquals("1.0.0", byPathSingle(report.updated, "mods/RemoteMod-2.0.jar").oldVersion);
		assertEquals("2.0.0", byPathSingle(report.updated, "mods/RemoteMod-2.0.jar").modVersion);
		assertEquals("1.0.0", byPathSingle(report.updated, "mods/RemoteMod-2.0.jar").oldModVersion);
		assertEquals("1.5.0", byPathSingle(report.updated, "mods/DepMod-1.5.jar").modVersion);
		assertEquals(1, byPath(report.updated, "mods/DepMod-1.5.jar").size());
		assertEquals(1, byPath(report.updated, "resourcepacks/RemoteRP-2.0.zip").size());
		assertEquals(1, byPath(report.updated, "shaderpacks/RemoteShader-2.0.zip").size());
		assertEquals(4, report.updated.size());

		assertEquals(2, report.noCompatible.size(), report.noCompatible.toString());
		assertTrue(report.noCompatible.stream().anyMatch(i -> i.name != null && i.name.contains("nocompat")), report.noCompatible.toString());
		assertTrue(report.noCompatible.stream().anyMatch(i -> i.name != null && i.name.contains("rpnocompat")), report.noCompatible.toString());
		assertFalse(Files.exists(newGame.resolve("mods/NoCompat-2.0.jar")));
		assertFalse(Files.exists(newGame.resolve("resourcepacks/RemoteNoCompatRP-2.0.zip")));

		// Local mods: only the compatible one is enabled; incompatible and conflicting ones are .disabled.
		assertArrayEqualsBytes(remoteNew, Files.readAllBytes(newGame.resolve("mods/RemoteMod-2.0.jar")));
		assertArrayEqualsBytes(depNew, Files.readAllBytes(newGame.resolve("mods/DepMod-1.5.jar")));
		assertArrayEqualsBytes(localGoodOld, Files.readAllBytes(newGame.resolve("mods/LocalGood.jar")));
		assertFalse(Files.exists(newGame.resolve("mods/LocalOldMc.jar")));
		assertTrue(Files.isRegularFile(newGame.resolve("mods/LocalOldMc.jar.disabled")));
		assertFalse(Files.exists(newGame.resolve("mods/LocalMissingMeta.jar")));
		assertTrue(Files.isRegularFile(newGame.resolve("mods/LocalMissingMeta.jar.disabled")));
		assertFalse(Files.exists(newGame.resolve("mods/LocalConflict.jar")));
		assertTrue(Files.isRegularFile(newGame.resolve("mods/LocalConflict.jar.disabled")));
		assertTrue(Files.isRegularFile(newGame.resolve("mods/Unknown.jar")));
		assertFalse(Files.exists(newGame.resolve("mods/Unknown.jar.disabled")));
		assertEquals("keep-me", readText(newGame.resolve("mods/existing-unknown.jar")));

		assertEquals("local.reason.mc_constraint", byPathSingle(report.localIncompatible, "mods/LocalOldMc.jar.disabled").reasonKey);
		assertEquals("local.reason.metadata_missing", byPathSingle(report.localIncompatible, "mods/LocalMissingMeta.jar.disabled").reasonKey);
		assertEquals("local.reason.conflict_remote", byPathSingle(report.localIncompatible, "mods/LocalConflict.jar.disabled").reasonKey);
		assertEquals("local.reason.resourcepack_incompatible", byPathSingle(report.localIncompatible, "resourcepacks/BadRP.zip").reasonKey);
		assertEquals("local.reason.resourcepack_incompatible", byPathSingle(report.localIncompatible, "resourcepacks/UnverifiableRP.zip").reasonKey);
		assertEquals("local.reason.shader_unverifiable", byPathSingle(report.localIncompatible, "shaderpacks/LocalShader.zip").reasonKey);
		assertEquals(6, report.localIncompatible.size(), report.localIncompatible.toString());

		assertEquals(1, byPath(report.installed, "mods/LocalGood.jar").size());
		assertEquals(1, byPath(report.installed, "resourcepacks/GoodRP.zip").size());
		assertEquals(1, byPath(report.installed, "resourcepacks/FolderPack").size());

		// Restored files and backups.
		assertEquals("world-data", readText(newGame.resolve("saves/World/level.dat")));
		assertEquals("old-config", readText(newGame.resolve("config/mymod.toml")));
		assertFalse(Files.exists(newGame.resolve("saves/World/session.lock")));
		assertEquals("{\"autoCheckOnStartup\":false,\"autoDownload\":false}", readText(newGame.resolve("config/autoupgrade.json")));
		assertTrue(report.notes.stream().anyMatch(n -> "report.note.shader_selection_cleared".equals(n.reasonKey)));
		String iris = readText(newGame.resolve("config/iris.properties"));
		assertTrue(iris.contains("shaderPack=\n"));
		assertTrue(iris.contains("enabled=true"));
		assertFalse(iris.contains("LocalShader.zip"));

		String options = readText(newGame.resolve("options.txt"));
		assertTrue(options.contains("resourcePacks:[\"vanilla\",\"fabric\",\"file/GoodRP.zip\"]"), options);
		assertTrue(options.contains("fov:0.5"));
		assertFalse(options.contains("BadRP.zip"));
		assertFalse(options.contains("RemoteNoCompatRP.zip"));
		assertFalse(options.contains("RemoteRP.zip"));
		assertTrue(options.contains("incompatibleResourcePacks:[]"));

		assertTrue(Files.isRegularFile(newGame.resolve("resourcepacks/BadRP.zip")));
		assertTrue(Files.isRegularFile(newGame.resolve("resourcepacks/UnverifiableRP.zip")));
		assertArrayEqualsBytes(goodRp, Files.readAllBytes(newGame.resolve("resourcepacks/GoodRP.zip")));
		assertTrue(Files.isRegularFile(newGame.resolve("shaderpacks/LocalShader.zip")));
		assertArrayEqualsBytes(localShader, Files.readAllBytes(newGame.resolve("shaderpacks/LocalShader.zip")));
		assertArrayEqualsBytes(remoteShaderNew, Files.readAllBytes(newGame.resolve("shaderpacks/RemoteShader-2.0.zip")));
		assertArrayEqualsBytes(remoteRpNew, Files.readAllBytes(newGame.resolve("resourcepacks/RemoteRP-2.0.zip")));

		List<Path> backupFiles;
		try (var walk = Files.walk(newGame.resolve("autoupgrade/backups"))) {
			backupFiles = walk.filter(Files::isRegularFile).toList();
		}
		Path configBackup = backupFiles.stream().filter(p -> p.toString().replace('\\', '/').endsWith("config/mymod.toml")).findFirst().orElse(null);
		assertNotNull(configBackup, backupFiles.toString());
		assertEquals("existing-config", readText(configBackup));
		Path optionsBackup = backupFiles.stream().filter(p -> p.endsWith("options.txt")).findFirst().orElse(null);
		assertNotNull(optionsBackup, backupFiles.toString());
		assertEquals("existing-options\n", readText(optionsBackup));

		// Tracked state and pending restart handling.
		StateData state = newEngine.loadState();
		assertEquals(4, state.tracked.size(), String.valueOf(state.tracked.stream().map(t -> t.projectId).toList()));
		assertTrue(state.tracked.stream().anyMatch(t -> "remoteprj".equals(t.projectId) && "mods/RemoteMod-2.0.jar".equals(t.path) && "2.0.0".equals(t.modVersion)));
		assertTrue(state.tracked.stream().anyMatch(t -> "depprj".equals(t.projectId) && "1.5.0".equals(t.modVersion)));
		assertTrue(state.pendingRestart.stream().anyMatch(p -> "options.txt".equals(p.path)));
		assertTrue(report.restartRequired.stream().anyMatch(r -> "mods/RemoteMod-2.0.jar".equals(r.path)));
		assertTrue(report.restartRequired.stream().anyMatch(r -> "mods/LocalGood.jar".equals(r.path)));
		assertTrue(report.restartRequired.stream().anyMatch(r -> "options.txt".equals(r.path)));
		assertNotNull(state.lastReport);
		assertEquals("bundle_import", state.lastReport.operation);

		int cleared = newEngine.acknowledgeStartup();
		assertTrue(cleared > 0);
		assertTrue(newEngine.loadState().pendingRestart.isEmpty());
		assertEquals(4, newEngine.loadState().tracked.size());
		assertFalse(Files.exists(newGame.resolve("autoupgrade/staging/import-" + IoUtils.fileTimestamp(CLOCK.instant()) + "-unused")));
	}

	@Test
	void maliciousManifestIsRejectedWithoutWritingOutsideGameDir() throws Exception {
		Path bundle = temp.resolve("evil.zip");
		String manifest = "{\"format\":1,\"entries\":[{\"kind\":\"file\",\"name\":\"evil\",\"source\":\"raw\",\"path\":\"../escaped.txt\"}]}";
		Map<String, byte[]> entries = new LinkedHashMap<>();
		entries.put("manifest.json", manifest.getBytes(StandardCharsets.UTF_8));
		entries.put("raw/../escaped.txt", "evil".getBytes(StandardCharsets.UTF_8));
		TestFixtures.writeZip(bundle, entries);
		Path game = temp.resolve("evil-game");
		AutoUpgradeEngine engine = new AutoUpgradeEngine(TestFixtures.context(game), new FakeModrinthApi(), CLOCK);
		AutoUpgradeException error = assertThrows(AutoUpgradeException.class, () -> engine.importBundle(bundle, new AutoUpgradeConfig()));
		assertEquals("bundle.error.unsafe_path", error.reasonKey());
		assertFalse(Files.exists(temp.resolve("escaped.txt")));
		assertFalse(Files.exists(game.resolve("escaped.txt")));
		StateData state = engine.loadState();
		assertEquals("failed", state.lastReport.status);
		assertEquals("bundle.error.unsafe_path", state.lastReport.failed.get(0).reasonKey);
	}

	@Test
	void corruptBlobHashFailsOnlyThatEntryAndLeavesExistingFileUntouched() throws Exception {
		Path game = temp.resolve("hash-game");
		TestFixtures.write(game.resolve("mods/Broken.jar"), "existing-enabled-jar");
		Path bundle = temp.resolve("hash-bundle.zip");
		byte[] blob = TestFixtures.createFabricModJar(temp.resolve("fixtures/blob.jar"), "blobmod", "1.0", "~26.4", ">=0.20.1", ">=25");
		BundleManifest manifest = new BundleManifest();
		manifest.bundleId = "hash-test";
		manifest.createdAt = "2026-12-15T00:00:00Z";
		ManifestEntry entry = new ManifestEntry();
		entry.kind = "mod";
		entry.name = "Broken.jar";
		entry.source = "local";
		entry.path = "mods/Broken.jar";
		entry.blob = "blobs/broken.bin";
		entry.sha512 = "0".repeat(128);
		entry.size = (long) blob.length;
		manifest.entries = new ArrayList<>(List.of(entry));
		Map<String, byte[]> zipEntries = new LinkedHashMap<>();
		zipEntries.put("manifest.json", JsonSupport.GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8));
		zipEntries.put("blobs/broken.bin", blob);
		TestFixtures.writeZip(bundle, zipEntries);

		AutoUpgradeEngine engine = new AutoUpgradeEngine(TestFixtures.context(game), new FakeModrinthApi(), CLOCK);
		OperationReport report = engine.importBundle(bundle, new AutoUpgradeConfig());
		assertEquals("existing-enabled-jar", readText(game.resolve("mods/Broken.jar")));
		assertFalse(Files.exists(game.resolve("mods/Broken.jar.disabled")));
		assertEquals(1, report.failed.size());
		assertEquals("bundle.reason.hash_mismatch", report.failed.get(0).reasonKey);
		assertEquals(OperationReport.STATUS_FAILED, report.status);
		assertTrue(report.localIncompatible.isEmpty());
	}

	@Test
	void missingManifestAndUnsupportedFormatGiveReadableErrors() throws Exception {
		Path noManifest = temp.resolve("nomanifest.zip");
		TestFixtures.writeZip(noManifest, "blobs/x.bin", new byte[]{1});
		Path game = temp.resolve("err-game");
		AutoUpgradeEngine engine = new AutoUpgradeEngine(TestFixtures.context(game), new FakeModrinthApi(), CLOCK);
		assertEquals("bundle.error.manifest_missing", assertThrows(AutoUpgradeException.class, () -> engine.importBundle(noManifest, new AutoUpgradeConfig())).reasonKey());

		Path future = temp.resolve("future.zip");
		TestFixtures.writeZip(future, "manifest.json", "{\"format\":999,\"entries\":[]}".getBytes(StandardCharsets.UTF_8));
		AutoUpgradeException error = assertThrows(AutoUpgradeException.class, () -> engine.importBundle(future, new AutoUpgradeConfig()));
		assertEquals("bundle.error.unsupported_format", error.reasonKey());
		assertEquals("999", error.detail());

		Path notZip = temp.resolve("notzip.zip");
		TestFixtures.write(notZip, "plain text");
		assertEquals("bundle.error.invalid_zip", assertThrows(AutoUpgradeException.class, () -> engine.importBundle(notZip, new AutoUpgradeConfig())).reasonKey());
	}

	private static void assertArrayEqualsBytes(byte[] expected, byte[] actual) {
		assertEquals(expected.length, actual.length, "byte length");
		for (int i = 0; i < expected.length; i++) {
			if (expected[i] != actual[i]) {
				throw new AssertionError("byte mismatch at " + i);
			}
		}
	}
}
