package dev.sinecraft.autoupgrade.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AutoUpgradeEngineUpdateTest {
	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-15T13:00:00Z"), ZoneOffset.UTC);

	@TempDir
	Path temp;

	private static TrackedEntry tracked(String projectId, String versionId, String versionNumber, String date, String kind, String path, String name) {
		TrackedEntry entry = new TrackedEntry();
		entry.projectId = projectId;
		entry.versionId = versionId;
		entry.versionNumber = versionNumber;
		entry.datePublished = date;
		entry.kind = kind;
		entry.path = path;
		entry.filename = PathSafety.basename(path);
		entry.name = name;
		entry.versionType = "release";
		entry.sourceBundle = "test-bundle";
		return entry;
	}

	private static ReportItem byPathSingle(List<ReportItem> items, String path) {
		List<ReportItem> found = items.stream().filter(i -> path.equals(i.path)).toList();
		assertEquals(1, found.size(), "expected one item for " + path + " in " + items);
		return found.get(0);
	}

	private static boolean hasReason(List<ReportItem> items, String reasonKey) {
		return items.stream().anyMatch(i -> reasonKey.equals(i.reasonKey));
	}

	private static void saveState(GameContext context, TrackedEntry... entries) throws Exception {
		StateData state = new StateData();
		state.tracked = new ArrayList<>(List.of(entries));
		StateStore.save(context, state);
	}

	private static String read(Path path) throws Exception {
		return Files.readString(path, StandardCharsets.UTF_8);
	}

	@Test
	void updateDownloadsVerifiesBacksUpReplacesTracksDependenciesAndRequestsRestart() throws Exception {
		Path game = temp.resolve("update-game");
		GameContext context = TestFixtures.context(game);
		byte[] oldMod = TestFixtures.createFabricModJar(game.resolve("mods/Old1.0.jar"), "oldmod", "1.0", "~26.4", ">=0.20.1", ">=25");
		byte[] oldPack = TestFixtures.createResourcePackZip(game.resolve("resourcepacks/OldPack.zip"), "{\"pack_format\":104,\"description\":\"old\"}");
		byte[] oldShader = TestFixtures.writeZipAndRead(game.resolve("shaderpacks/OldShader.zip"), "shaders/a.glsl", "// old".getBytes(StandardCharsets.UTF_8));
		byte[] oldNoCompat = TestFixtures.createFabricModJar(game.resolve("mods/NoCompat.jar"), "nocompat", "1.0", "~26.4", ">=0.20.1", ">=25");
		byte[] oldBetaOnly = TestFixtures.createFabricModJar(game.resolve("mods/BetaOnly.jar"), "betaonly", "1.0", "~26.4", ">=0.20.1", ">=25");
		byte[] oldLatest = TestFixtures.createFabricModJar(game.resolve("mods/Latest.jar"), "latestmod", "1.0", "~26.4", ">=0.20.1", ">=25");

		byte[] newMod = TestFixtures.createFabricModJar(temp.resolve("new/Old2.0.jar"), "oldmod", "2.0", "~26.4", ">=0.20.1", ">=25");
		byte[] newPack = TestFixtures.createResourcePackZip(temp.resolve("new/Pack2.0.zip"), "{\"pack_format\":104,\"description\":\"new\"}");
		byte[] newShader = TestFixtures.writeZipAndRead(temp.resolve("new/Shader2.0.zip"), "shaders/a.glsl", "// new".getBytes(StandardCharsets.UTF_8));
		byte[] newDep = TestFixtures.createFabricModJar(temp.resolve("new/Dep1.0.jar"), "depmod", "1.0", "~26.4", ">=0.20.1", ">=25");

		FakeModrinthApi api = new FakeModrinthApi();
		api.addProject("p1", "mod", "Old Mod");
		api.addVersion("p1", "p1-v1", "1.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "Old1.0.jar", oldMod);
		var p1New = api.addVersion("p1", "p1-v2", "2.0", "release", "2026-02-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "Old-2.0-renamed.jar", newMod);
		api.addDependency(p1New, "p7", null, "required");
		api.addDependency(p1New, "opt1", null, "optional");
		api.addProject("p7", "mod", "Dependency");
		api.addVersion("p7", "p7-v1", "1.0", "release", "2026-02-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "Dep1.0.jar", newDep);

		api.addProject("p2", "resourcepack", "Pack");
		api.addVersion("p2", "p2-v1", "1.0", "release", "2026-01-01T00:00:00Z", List.of("minecraft"), List.of("26.4"), "OldPack.zip", oldPack);
		api.addVersion("p2", "p2-v2", "2.0", "release", "2026-02-01T00:00:00Z", List.of("minecraft"), List.of("26.4"), "Pack-renamed-2.0.zip", newPack);

		api.addProject("p3", "shader", "Shader");
		api.addVersion("p3", "p3-v1", "1.0", "release", "2026-01-01T00:00:00Z", List.of("iris"), List.of("26.4"), "OldShader.zip", oldShader);
		api.addVersion("p3", "p3-v2", "2.0", "release", "2026-02-01T00:00:00Z", List.of("iris", "optifine"), List.of("26.4"), "Shader-2.0.zip", newShader);

		api.addProject("p4", "mod", "No Compat");
		api.addVersion("p4", "p4-v2", "2.0", "release", "2026-02-01T00:00:00Z", List.of("fabric"), List.of("26.2"), "NoCompat2.jar", oldNoCompat);

		api.addProject("p5", "mod", "Beta Only");
		api.addVersion("p5", "p5-v2", "2.0-beta", "beta", "2026-02-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "BetaOnly-2.0-beta.jar", oldBetaOnly);

		api.addProject("p6", "mod", "Missing File");
		api.addVersion("p6", "p6-v1", "1.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "Missing-1.0.jar", newDep);

		api.addProject("p8", "mod", "Latest");
		api.addVersion("p8", "p8-v1", "1.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "Latest.jar", oldLatest);

		saveState(context,
			tracked("p1", "p1-v1", "1.0", "2026-01-01T00:00:00Z", "mod", "mods/Old1.0.jar", "Old Mod 1.0"),
			tracked("p2", "p2-v1", "1.0", "2026-01-01T00:00:00Z", "resourcepack", "resourcepacks/OldPack.zip", "Pack 1.0"),
			tracked("p3", "p3-v1", "1.0", "2026-01-01T00:00:00Z", "shader", "shaderpacks/OldShader.zip", "Shader 1.0"),
			tracked("p4", "p4-v1", "1.0", "2026-01-01T00:00:00Z", "mod", "mods/NoCompat.jar", "No Compat 1.0"),
			tracked("p5", "p5-v1", "1.0", "2026-01-01T00:00:00Z", "mod", "mods/BetaOnly.jar", "Beta Only 1.0"),
			tracked("p6", "p6-v1", "1.0", "2026-01-01T00:00:00Z", "mod", "mods/Missing-1.0.jar", "Missing File 1.0"),
			tracked("p8", "p8-v1", "1.0", "2026-01-01T00:00:00Z", "mod", "mods/Latest.jar", "Latest 1.0")
		);

		AutoUpgradeEngine engine = new AutoUpgradeEngine(context, api, CLOCK);
		AutoUpgradeConfig config = new AutoUpgradeConfig();
		OperationReport report = engine.checkForUpdates(config, false, false);

		assertEquals("update_check_manual", report.operation);
		assertEquals(OperationReport.STATUS_SUCCESS, report.status, report.failed + " / " + report.noCompatible);
		assertTrue(report.failed.isEmpty(), report.failed.toString());
		assertTrue(api.downloadCalls >= 5);

		// Root update uses its existing path even if the new file has a different name.
		ReportItem rootUpdate = byPathSingle(report.updated, "mods/Old1.0.jar");
		assertEquals("1.0", rootUpdate.oldVersion);
		assertEquals("2.0", rootUpdate.newVersion);
		assertEquals("2.0", rootUpdate.modVersion);
		assertEquals("remote.reason.updated", rootUpdate.reasonKey);
		assertTrue(hasReason(report.updated, "remote.reason.dependency_installed"));
		byPathSingle(report.updated, "mods/Dep1.0.jar");
		byPathSingle(report.updated, "resourcepacks/OldPack.zip");
		byPathSingle(report.updated, "shaderpacks/OldShader.zip");
		ReportItem reinstalled = byPathSingle(report.updated, "mods/Missing-1.0.jar");
		assertEquals("remote.reason.reinstalled_missing", reinstalled.reasonKey);
		byPathSingle(report.upToDate, "mods/Latest.jar");
		assertEquals(2, report.noCompatible.size(), report.noCompatible.toString());
		assertTrue(report.noCompatible.stream().anyMatch(i -> "mods/NoCompat.jar".equals(i.path)));
		assertTrue(report.noCompatible.stream().anyMatch(i -> "mods/BetaOnly.jar".equals(i.path)));
		assertTrue(report.notes.stream().anyMatch(n -> "report.note.optional_dependency".equals(n.reasonKey)));

		// Files: replaced old path, dep installed, incompatible untouched, missing reinstalled.
		assertEquals(new String(newMod, StandardCharsets.ISO_8859_1), new String(Files.readAllBytes(game.resolve("mods/Old1.0.jar")), StandardCharsets.ISO_8859_1));
		assertFalse(Files.exists(game.resolve("mods/Old-2.0-renamed.jar")));
		assertTrue(Files.isRegularFile(game.resolve("mods/Dep1.0.jar")));
		assertEquals(new String(newPack, StandardCharsets.ISO_8859_1), new String(Files.readAllBytes(game.resolve("resourcepacks/OldPack.zip")), StandardCharsets.ISO_8859_1));
		assertFalse(Files.exists(game.resolve("resourcepacks/Pack-renamed-2.0.zip")));
		assertEquals(new String(newShader, StandardCharsets.ISO_8859_1), new String(Files.readAllBytes(game.resolve("shaderpacks/OldShader.zip")), StandardCharsets.ISO_8859_1));
		assertFalse(Files.exists(game.resolve("shaderpacks/Shader-2.0.zip")));
		assertEquals(new String(oldNoCompat, StandardCharsets.ISO_8859_1), new String(Files.readAllBytes(game.resolve("mods/NoCompat.jar")), StandardCharsets.ISO_8859_1));
		assertEquals(new String(oldBetaOnly, StandardCharsets.ISO_8859_1), new String(Files.readAllBytes(game.resolve("mods/BetaOnly.jar")), StandardCharsets.ISO_8859_1));
		assertTrue(Files.isRegularFile(game.resolve("mods/Missing-1.0.jar")));

		// Backups of replaced files.
		List<Path> backups;
		try (var walk = Files.walk(game.resolve("autoupgrade/backups"))) {
			backups = walk.filter(Files::isRegularFile).toList();
		}
		Path modBackup = backups.stream().filter(p -> p.toString().replace('\\', '/').endsWith("mods/Old1.0.jar")).findFirst().orElse(null);
		assertNotNull(modBackup, backups.toString());
		assertEquals(new String(oldMod, StandardCharsets.ISO_8859_1), new String(Files.readAllBytes(modBackup), StandardCharsets.ISO_8859_1));
		Path packBackup = backups.stream().filter(p -> p.toString().replace('\\', '/').endsWith("resourcepacks/OldPack.zip")).findFirst().orElse(null);
		assertNotNull(packBackup, backups.toString());
		assertEquals(new String(oldPack, StandardCharsets.ISO_8859_1), new String(Files.readAllBytes(packBackup), StandardCharsets.ISO_8859_1));

		// Restart-required list and persistent state.
		assertEquals(5, report.restartRequired.size(), report.restartRequired.toString());
		assertTrue(report.restartRequired.stream().anyMatch(i -> "mods/Old1.0.jar".equals(i.path)));
		assertTrue(report.restartRequired.stream().anyMatch(i -> "mods/Dep1.0.jar".equals(i.path)));
		assertTrue(report.restartRequired.stream().anyMatch(i -> "resourcepacks/OldPack.zip".equals(i.path)));
		StateData state = engine.loadState();
		assertNotNull(state.lastCheckAt);
		assertEquals("update_check_manual", state.lastReport.operation);
		assertEquals(8, state.tracked.size());
		TrackedEntry p1State = state.tracked.stream().filter(t -> "p1".equals(t.projectId)).findFirst().orElseThrow();
		assertEquals("p1-v2", p1State.versionId);
		assertEquals("mods/Old1.0.jar", p1State.path);
		assertEquals("2.0", p1State.modVersion);
		assertTrue(state.tracked.stream().anyMatch(t -> "p7".equals(t.projectId) && "mods/Dep1.0.jar".equals(t.path) && "1.0".equals(t.modVersion)));
		assertEquals(5, state.pendingRestart.size());

		// Second check is idempotent: no downloads, everything tracked is up to date or unsupported.
		OperationReport second = engine.checkForUpdates(config, false, false);
		assertTrue(second.updated.isEmpty(), second.updated.toString());
		assertEquals(6, second.upToDate.size(), second.upToDate.toString());
		assertEquals(2, second.noCompatible.size(), second.noCompatible.toString());
		assertEquals(5, engine.loadState().pendingRestart.size());

		// On next client start, pending restart markers are acknowledged.
		assertEquals(5, engine.acknowledgeStartup());
		assertTrue(engine.loadState().pendingRestart.isEmpty());
	}

	@Test
	void autoDownloadOffOnlyReportsAvailableUntilOneClickUpdate() throws Exception {
		Path game = temp.resolve("available-game");
		GameContext context = TestFixtures.context(game);
		byte[] oldMod = TestFixtures.createFabricModJar(game.resolve("mods/Mod.zip"), "modx", "1.0", "~26.4", ">=0.20.1", ">=25");
		byte[] newMod = TestFixtures.createFabricModJar(temp.resolve("new/Mod2.jar"), "modx", "2.0", "~26.4", ">=0.20.1", ">=25");
		FakeModrinthApi api = new FakeModrinthApi();
		api.addProject("px", "mod", "Mod X");
		api.addVersion("px", "px-v1", "1.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "Mod.zip", oldMod);
		api.addVersion("px", "px-v2", "2.0", "release", "2026-02-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "Mod-2.0.jar", newMod);
		saveState(context, tracked("px", "px-v1", "1.0", "2026-01-01T00:00:00Z", "mod", "mods/Mod.zip", "Mod X 1.0"));
		AutoUpgradeEngine engine = new AutoUpgradeEngine(context, api, CLOCK);
		AutoUpgradeConfig config = new AutoUpgradeConfig();
		config.autoDownload = false;

		OperationReport checkOnly = engine.checkForUpdates(config, false, false);
		assertEquals(1, checkOnly.available.size());
		assertEquals("remote.reason.update_available", checkOnly.available.get(0).reasonKey);
		assertTrue(checkOnly.updated.isEmpty());
		assertEquals(new String(oldMod, StandardCharsets.ISO_8859_1), new String(Files.readAllBytes(game.resolve("mods/Mod.zip")), StandardCharsets.ISO_8859_1));
		assertTrue(engine.loadState().pendingRestart.isEmpty());

		OperationReport oneClick = engine.checkForUpdates(config, false, true);
		assertEquals(1, oneClick.updated.size());
		assertEquals("update_manual", oneClick.operation);
		assertTrue(oneClick.available.isEmpty());
		assertEquals(new String(newMod, StandardCharsets.ISO_8859_1), new String(Files.readAllBytes(game.resolve("mods/Mod.zip")), StandardCharsets.ISO_8859_1));
		assertEquals(1, engine.loadState().pendingRestart.size());
	}

	@Test
	void resourcePackAndShaderUpdatesCanBeDisabled() throws Exception {
		Path game = temp.resolve("toggle-game");
		GameContext context = TestFixtures.context(game);
		byte[] oldPack = TestFixtures.createResourcePackZip(game.resolve("resourcepacks/P.zip"), "{\"pack_format\":104,\"description\":\"old\"}");
		byte[] newPack = TestFixtures.createResourcePackZip(temp.resolve("new/P2.zip"), "{\"pack_format\":104,\"description\":\"new\"}");
		byte[] oldShader = TestFixtures.writeZipAndRead(game.resolve("shaderpacks/S.zip"), "shaders/a.glsl", "// old".getBytes(StandardCharsets.UTF_8));
		byte[] newShader = TestFixtures.writeZipAndRead(temp.resolve("new/S2.zip"), "shaders/a.glsl", "// new".getBytes(StandardCharsets.UTF_8));
		FakeModrinthApi api = new FakeModrinthApi();
		api.addProject("rp", "resourcepack", "Pack");
		api.addVersion("rp", "rp-v1", "1.0", "release", "2026-01-01T00:00:00Z", List.of("minecraft"), List.of("26.4"), "P.zip", oldPack);
		api.addVersion("rp", "rp-v2", "2.0", "release", "2026-02-01T00:00:00Z", List.of("minecraft"), List.of("26.4"), "P2.zip", newPack);
		api.addProject("sh", "shader", "Shader");
		api.addVersion("sh", "sh-v1", "1.0", "release", "2026-01-01T00:00:00Z", List.of("iris"), List.of("26.4"), "S.zip", oldShader);
		api.addVersion("sh", "sh-v2", "2.0", "release", "2026-02-01T00:00:00Z", List.of("iris"), List.of("26.4"), "S2.zip", newShader);
		saveState(context,
			tracked("rp", "rp-v1", "1.0", "2026-01-01T00:00:00Z", "resourcepack", "resourcepacks/P.zip", "Pack 1.0"),
			tracked("sh", "sh-v1", "1.0", "2026-01-01T00:00:00Z", "shader", "shaderpacks/S.zip", "Shader 1.0")
		);
		AutoUpgradeConfig config = new AutoUpgradeConfig();
		config.includeResourcePacksAndShaders = false;
		OperationReport report = new AutoUpgradeEngine(context, api, CLOCK).checkForUpdates(config, false, false);
		assertTrue(report.updated.isEmpty());
		assertTrue(report.noCompatible.isEmpty());
		assertTrue(report.notes.stream().anyMatch(n -> "report.note.resourcepack_updates_disabled".equals(n.reasonKey) && "2".equals(n.detail)));
		assertEquals(0, api.downloadCalls);
		assertEquals(new String(oldPack, StandardCharsets.ISO_8859_1), new String(Files.readAllBytes(game.resolve("resourcepacks/P.zip")), StandardCharsets.ISO_8859_1));
	}

	@Test
	void hashMismatchKeepsOldFileAndIsReportedAsFailure() throws Exception {
		Path game = temp.resolve("mismatch-game");
		GameContext context = TestFixtures.context(game);
		byte[] oldMod = TestFixtures.createFabricModJar(game.resolve("mods/M.jar"), "mismatchmod", "1.0", "~26.4", ">=0.20.1", ">=25");
		byte[] newMod = TestFixtures.createFabricModJar(temp.resolve("new/M2.jar"), "mismatchmod", "2.0", "~26.4", ">=0.20.1", ">=25");
		FakeModrinthApi api = new FakeModrinthApi();
		api.addProject("pm", "mod", "Mismatch");
		api.addVersion("pm", "pm-v1", "1.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "M.jar", oldMod);
		var bad = api.addVersion("pm", "pm-v2", "2.0", "release", "2026-02-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "M2.jar", newMod);
		bad.files.get(0).hashes.sha512 = "0".repeat(128);
		saveState(context, tracked("pm", "pm-v1", "1.0", "2026-01-01T00:00:00Z", "mod", "mods/M.jar", "Mismatch 1.0"));
		AutoUpgradeEngine engine = new AutoUpgradeEngine(context, api, CLOCK);
		OperationReport report = engine.checkForUpdates(new AutoUpgradeConfig(), false, false);
		assertEquals(OperationReport.STATUS_FAILED, report.status);
		assertTrue(report.updated.isEmpty());
		assertEquals(1, report.failed.size());
		assertEquals("remote.reason.download_failed", report.failed.get(0).reasonKey);
		assertEquals(new String(oldMod, StandardCharsets.ISO_8859_1), new String(Files.readAllBytes(game.resolve("mods/M.jar")), StandardCharsets.ISO_8859_1));
		assertTrue(engine.loadState().pendingRestart.isEmpty());
		assertEquals("pm-v1", engine.loadState().tracked.get(0).versionId);
	}

	@Test
	void networkFailureIsReportedAsCheckFailedWithoutTouchingFiles() throws Exception {
		Path game = temp.resolve("network-game");
		GameContext context = TestFixtures.context(game);
		byte[] oldMod = TestFixtures.createFabricModJar(game.resolve("mods/N.jar"), "netmod", "1.0", "~26.4", ">=0.20.1", ">=25");
		FakeModrinthApi api = new FakeModrinthApi();
		api.addProject("pn", "mod", "Net");
		api.addVersion("pn", "pn-v1", "1.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "N.jar", oldMod);
		saveState(context, tracked("pn", "pn-v1", "1.0", "2026-01-01T00:00:00Z", "mod", "mods/N.jar", "Net 1.0"));
		api.failProject("pn");
		AutoUpgradeEngine engine = new AutoUpgradeEngine(context, api, CLOCK);
		OperationReport report = engine.checkForUpdates(new AutoUpgradeConfig(), true, false);
		assertEquals("update_check_startup", report.operation);
		assertEquals(OperationReport.STATUS_FAILED, report.status);
		assertEquals("remote.reason.check_failed", report.failed.get(0).reasonKey);
		assertEquals("simulated network failure", report.failed.get(0).detail);
		assertEquals(new String(oldMod, StandardCharsets.ISO_8859_1), new String(Files.readAllBytes(game.resolve("mods/N.jar")), StandardCharsets.ISO_8859_1));
		StateData state = engine.loadState();
		assertNotNull(state.lastCheckAt);
		assertEquals("failed", state.lastReport.status);
	}

	@Test
	void requiredDependencyNoCompatibleBlocksParentInstall() throws Exception {
		Path game = temp.resolve("dep-block-game");
		GameContext context = TestFixtures.context(game);
		byte[] oldMod = TestFixtures.createFabricModJar(game.resolve("mods/Parent.jar"), "parentmod", "1.0", "~26.4", ">=0.20.1", ">=25");
		byte[] newMod = TestFixtures.createFabricModJar(temp.resolve("new/Parent2.jar"), "parentmod", "2.0", "~26.4", ">=0.20.1", ">=25");
		FakeModrinthApi api = new FakeModrinthApi();
		api.addProject("parent", "mod", "Parent");
		api.addVersion("parent", "parent-v1", "1.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "Parent.jar", oldMod);
		var parentV2 = api.addVersion("parent", "parent-v2", "2.0", "release", "2026-02-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "Parent2.jar", newMod);
		api.addDependency(parentV2, "depmissing", null, "required");
		api.addProject("depmissing", "mod", "Dep Missing");
		api.addVersion("depmissing", "dm-v1", "1.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.2"), "DepMissing.jar", newMod);
		saveState(context, tracked("parent", "parent-v1", "1.0", "2026-01-01T00:00:00Z", "mod", "mods/Parent.jar", "Parent 1.0"));
		AutoUpgradeEngine engine = new AutoUpgradeEngine(context, api, CLOCK);
		OperationReport report = engine.checkForUpdates(new AutoUpgradeConfig(), false, false);
		assertTrue(report.updated.isEmpty(), report.updated.toString());
		assertTrue(report.noCompatible.size() >= 2, report.noCompatible.toString());
		assertTrue(hasReason(report.noCompatible, "remote.reason.dependency_no_compatible"));
		assertTrue(hasReason(report.noCompatible, "remote.reason.required_dependency_unavailable"));
		assertEquals(new String(oldMod, StandardCharsets.ISO_8859_1), new String(Files.readAllBytes(game.resolve("mods/Parent.jar")), StandardCharsets.ISO_8859_1));
		assertFalse(Files.exists(game.resolve("mods/Parent2.jar")));
		assertFalse(Files.exists(game.resolve("mods/DepMissing.jar")));
		assertTrue(engine.loadState().pendingRestart.isEmpty());
	}

	@Test
	void updatedDependencyReusesTrackedPathAndLeavesNoDuplicateJar() throws Exception {
		Path game = temp.resolve("dep-path-game");
		GameContext context = TestFixtures.context(game);
		byte[] parentOld = TestFixtures.createFabricModJar(game.resolve("mods/Parent.jar"), "parentmod", "1.0", "~26.4", ">=0.20.1", ">=25");
		byte[] parentNew = TestFixtures.createFabricModJar(temp.resolve("new/Parent2.jar"), "parentmod", "2.0", "~26.4", ">=0.20.1", ">=25");
		byte[] depOld = TestFixtures.createFabricModJar(game.resolve("mods/ExistingDep-1.0.jar"), "depmod", "1.0.0", "~26.4", ">=0.20.1", ">=25");
		byte[] depNew = TestFixtures.createFabricModJar(temp.resolve("new/ExistingDep-2.0.jar"), "depmod", "2.0.0+mc26.4", "~26.4", ">=0.20.1", ">=25");
		FakeModrinthApi api = new FakeModrinthApi();
		api.addProject("parent", "mod", "Parent");
		api.addVersion("parent", "parent-v1", "1.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "Parent.jar", parentOld);
		var parentV2 = api.addVersion("parent", "parent-v2", "2.0", "release", "2026-02-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "Parent-2.0.jar", parentNew);
		api.addDependency(parentV2, "depx", null, "required");
		api.addProject("depx", "mod", "Dep X");
		api.addVersion("depx", "depx-v1", "1.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "ExistingDep-1.0.jar", depOld);
		api.addVersion("depx", "depx-v2", "2.0", "release", "2026-02-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "ExistingDep-2.0.jar", depNew);
		TrackedEntry depTracked = tracked("depx", "depx-v1", "1.0", "2026-01-01T00:00:00Z", "mod", "mods/ExistingDep-1.0.jar", "Dep X 1.0");
		depTracked.modVersion = "1.0.0";
		saveState(context,
			tracked("parent", "parent-v1", "1.0", "2026-01-01T00:00:00Z", "mod", "mods/Parent.jar", "Parent 1.0"),
			depTracked
		);
		AutoUpgradeEngine engine = new AutoUpgradeEngine(context, api, CLOCK);
		OperationReport report = engine.checkForUpdates(new AutoUpgradeConfig(), false, false);
		assertTrue(report.failed.isEmpty(), report.failed.toString());
		assertEquals(new String(depNew, StandardCharsets.ISO_8859_1), new String(Files.readAllBytes(game.resolve("mods/ExistingDep-1.0.jar")), StandardCharsets.ISO_8859_1));
		assertFalse(Files.exists(game.resolve("mods/ExistingDep-2.0.jar")));
		assertFalse(Files.exists(game.resolve("mods/Parent-2.0.jar")));
		assertEquals(1, Files.list(game.resolve("mods")).filter(p -> p.getFileName().toString().startsWith("ExistingDep-")).count());
		TrackedEntry depState = engine.loadState().tracked.stream().filter(t -> "depx".equals(t.projectId)).findFirst().orElseThrow();
		assertEquals("mods/ExistingDep-1.0.jar", depState.path);
		assertEquals("depx-v2", depState.versionId);
		assertEquals("2.0", depState.versionNumber);
		assertEquals("2.0.0+mc26.4", depState.modVersion);
		ReportItem depReport = byPathSingle(report.updated, "mods/ExistingDep-1.0.jar");
		assertEquals("1.0", depReport.oldVersion);
		assertEquals("2.0", depReport.newVersion);
		assertEquals("1.0.0", depReport.oldModVersion);
		assertEquals("2.0.0+mc26.4", depReport.modVersion);
		assertEquals("remote.reason.dependency_updated", depReport.reasonKey);
	}

	@Test
	void requiredDependencyDownloadFailureBlocksParentInstall() throws Exception {
		Path game = temp.resolve("dep-download-game");
		GameContext context = TestFixtures.context(game);
		byte[] oldMod = TestFixtures.createFabricModJar(game.resolve("mods/Parent.jar"), "parentmod", "1.0", "~26.4", ">=0.20.1", ">=25");
		byte[] newMod = TestFixtures.createFabricModJar(temp.resolve("new/Parent2.jar"), "parentmod", "2.0", "~26.4", ">=0.20.1", ">=25");
		byte[] dep = TestFixtures.createFabricModJar(temp.resolve("new/Dep.jar"), "depmod2", "1.0", "~26.4", ">=0.20.1", ">=25");
		FakeModrinthApi api = new FakeModrinthApi();
		api.addProject("parent", "mod", "Parent");
		api.addVersion("parent", "parent-v1", "1.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "Parent.jar", oldMod);
		var parentV2 = api.addVersion("parent", "parent-v2", "2.0", "release", "2026-02-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "Parent2.jar", newMod);
		api.addDependency(parentV2, "dep2", null, "required");
		api.addProject("dep2", "mod", "Dep 2");
		api.addVersion("dep2", "dep2-v1", "1.0", "release", "2026-02-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "Dep2.jar", dep);
		api.failDownload("Dep2.jar");
		saveState(context, tracked("parent", "parent-v1", "1.0", "2026-01-01T00:00:00Z", "mod", "mods/Parent.jar", "Parent 1.0"));
		AutoUpgradeEngine engine = new AutoUpgradeEngine(context, api, CLOCK);
		OperationReport report = engine.checkForUpdates(new AutoUpgradeConfig(), false, false);
		assertTrue(report.updated.isEmpty(), report.updated.toString());
		assertTrue(hasReason(report.failed, "remote.reason.download_failed"));
		assertTrue(hasReason(report.failed, "remote.reason.required_dependency_failed"));
		assertEquals(new String(oldMod, StandardCharsets.ISO_8859_1), new String(Files.readAllBytes(game.resolve("mods/Parent.jar")), StandardCharsets.ISO_8859_1));
		assertFalse(Files.exists(game.resolve("mods/Dep2.jar")));
		assertFalse(Files.exists(game.resolve("mods/Parent2.jar")));
	}
}
