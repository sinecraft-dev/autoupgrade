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
import static org.junit.jupiter.api.Assertions.assertTrue;

class DependencyPolicyTest {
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

	private static void saveState(GameContext context, TrackedEntry... entries) throws Exception {
		StateData state = new StateData();
		state.tracked = new ArrayList<>(List.of(entries));
		StateStore.save(context, state);
	}

	private static String text(Path path) throws Exception {
		return Files.readString(path, StandardCharsets.ISO_8859_1);
	}

	private static byte[] createMod(String id, String version) throws Exception {
		Path dir = Path.of("build", "test-tmp");
		Files.createDirectories(dir);
		Path path = Files.createTempFile(dir, "au-dep-policy-", ".jar");
		return TestFixtures.createFabricModJar(path, id, version, "~26.4", ">=0.20.1", ">=25");
	}

	private static FakeModrinthApi updateApi(byte[] oldRoot, byte[] newRoot, byte[] dep) {
		FakeModrinthApi api = new FakeModrinthApi();
		api.addProject("p1", "mod", "Root Mod");
		api.addVersion("p1", "p1-v1", "1.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "Root-1.0.jar", oldRoot);
		var v2 = api.addVersion("p1", "p1-v2", "2.0", "release", "2026-02-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "Root-2.0.jar", newRoot);
		api.addDependency(v2, "p7", null, "required");
		api.addProject("p7", "mod", "Dep Mod");
		api.addVersion("p7", "p7-v1", "1.0", "release", "2026-02-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "Dep-1.0.jar", dep);
		return api;
	}

	@Test
	void disablingDependencyAutoInstallSkipsUpdateThatNeedsNewDependency() throws Exception {
		byte[] oldRoot = createMod("rootmod", "1.0");
		byte[] newRoot = createMod("rootmod", "2.0");
		byte[] dep = createMod("depmod", "1.0");
		Path game = temp.resolve("game-disabled");
		GameContext context = TestFixtures.context(game);
		Path rootPath = game.resolve("mods/Root-1.0.jar");
		TestFixtures.writeBytes(rootPath, oldRoot);
		saveState(context, tracked("p1", "p1-v1", "1.0", "2026-01-01T00:00:00Z", "mod", "mods/Root-1.0.jar", "Root Mod 1.0"));

		AutoUpgradeConfig config = new AutoUpgradeConfig();
		config.autoInstallRequiredDependencies = false;
		OperationReport report = new AutoUpgradeEngine(context, updateApi(oldRoot, newRoot, dep), CLOCK).checkForUpdates(config, false, true);

		assertTrue(report.updated.isEmpty(), report.updated.toString());
		assertTrue(report.newDependencies.isEmpty(), report.newDependencies.toString());
		assertEquals(1, report.dependencySkipped.size(), report.dependencySkipped.toString());
		assertEquals("remote.reason.dependency_install_disabled", report.dependencySkipped.get(0).reasonKey);
		assertTrue(report.dependencySkipped.get(0).detail.contains("p1 2.0"), report.dependencySkipped.get(0).detail);
		assertEquals(text(rootPath), new String(oldRoot, StandardCharsets.ISO_8859_1));
		assertFalse(Files.exists(game.resolve("mods/Root-2.0.jar")));
		assertFalse(Files.exists(game.resolve("mods/Dep-1.0.jar")));
		StateData state = StateStore.load(context, CLOCK.instant());
		assertEquals(1, state.tracked.size());
		assertEquals("p1-v1", state.tracked.get(0).versionId);
		assertTrue(state.pendingRestart.isEmpty());
	}

	@Test
	void existingTrackedDependencySatisfiesDisabledAutoInstall() throws Exception {
		byte[] oldRoot = createMod("rootmod", "1.0");
		byte[] newRoot = createMod("rootmod", "2.0");
		byte[] dep = createMod("depmod", "1.0");
		Path game = temp.resolve("game-existing-dep");
		GameContext context = TestFixtures.context(game);
		Path rootPath = game.resolve("mods/Root-1.0.jar");
		Path depPath = game.resolve("mods/Dep-1.0.jar");
		TestFixtures.writeBytes(rootPath, oldRoot);
		TestFixtures.writeBytes(depPath, dep);
		saveState(context,
			tracked("p1", "p1-v1", "1.0", "2026-01-01T00:00:00Z", "mod", "mods/Root-1.0.jar", "Root Mod 1.0"),
			tracked("p7", "p7-v1", "1.0", "2026-02-01T00:00:00Z", "mod", "mods/Dep-1.0.jar", "Dep Mod 1.0"));

		AutoUpgradeConfig config = new AutoUpgradeConfig();
		config.autoInstallRequiredDependencies = false;
		OperationReport report = new AutoUpgradeEngine(context, updateApi(oldRoot, newRoot, dep), CLOCK).checkForUpdates(config, false, true);

		assertTrue(report.failed.isEmpty(), report.failed.toString());
		assertTrue(report.dependencySkipped.isEmpty(), report.dependencySkipped.toString());
		assertTrue(report.newDependencies.isEmpty(), report.newDependencies.toString());
		assertEquals(1, report.updated.size(), report.updated.toString());
		assertEquals("mods/Root-1.0.jar", report.updated.get(0).path);
		assertEquals("remote.reason.updated", report.updated.get(0).reasonKey);
		assertEquals(new String(newRoot, StandardCharsets.ISO_8859_1), text(rootPath));
		assertEquals(new String(dep, StandardCharsets.ISO_8859_1), text(depPath));
		assertEquals(2, StateStore.load(context, CLOCK.instant()).tracked.size());
	}

	@Test
	void defaultAutoInstallRecordsNewDependencyInDedicatedReportList() throws Exception {
		byte[] oldRoot = createMod("rootmod", "1.0");
		byte[] newRoot = createMod("rootmod", "2.0");
		byte[] dep = createMod("depmod", "1.0");
		Path game = temp.resolve("game-default");
		GameContext context = TestFixtures.context(game);
		TestFixtures.writeBytes(game.resolve("mods/Root-1.0.jar"), oldRoot);
		saveState(context, tracked("p1", "p1-v1", "1.0", "2026-01-01T00:00:00Z", "mod", "mods/Root-1.0.jar", "Root Mod 1.0"));

		OperationReport report = new AutoUpgradeEngine(context, updateApi(oldRoot, newRoot, dep), CLOCK).checkForUpdates(new AutoUpgradeConfig(), false, true);

		assertTrue(report.failed.isEmpty(), report.failed.toString());
		assertEquals(2, report.updated.size(), report.updated.toString());
		assertEquals(1, report.newDependencies.size(), report.newDependencies.toString());
		ReportItem added = report.newDependencies.get(0);
		assertEquals("mods/Dep-1.0.jar", added.path);
		assertEquals("remote.reason.new_dependency", added.reasonKey);
		assertEquals("p1 2.0", added.detail);
		assertTrue(Files.isRegularFile(game.resolve("mods/Dep-1.0.jar")));
		assertTrue(StateStore.load(context, CLOCK.instant()).tracked.stream().anyMatch(t -> "p7".equals(t.projectId)));
	}

	@Test
	void importRespectsDependencyAutoInstallFlagAndReportsAddedDependencies() throws Exception {
		byte[] oldRoot = createMod("rootmod", "1.0");
		byte[] newRoot = createMod("rootmod", "2.0");
		byte[] dep = createMod("depmod", "1.0");

		Path sourceGame = temp.resolve("import-source");
		GameContext sourceContext = TestFixtures.context(sourceGame);
		TestFixtures.writeBytes(sourceGame.resolve("mods/Root-1.0.jar"), oldRoot);
		FakeModrinthApi sourceApi = new FakeModrinthApi();
		sourceApi.addProject("p1", "mod", "Root Mod");
		sourceApi.addVersion("p1", "p1-v1", "1.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "Root-1.0.jar", oldRoot);
		BundleExporter.ExportOutcome exported = new BundleExporter(sourceContext, sourceApi, CLOCK).exportBundle(sourceGame.resolve("autoupgrade/bundles/test.zip"));

		Path disabledGame = temp.resolve("import-disabled");
		GameContext disabledContext = TestFixtures.context(disabledGame);
		AutoUpgradeConfig disabled = new AutoUpgradeConfig();
		disabled.autoInstallRequiredDependencies = false;
		OperationReport disabledReport = new BundleImporter(disabledContext, updateApi(oldRoot, newRoot, dep), CLOCK).importBundle(exported.bundlePath(), disabled).report();
		assertEquals(1, disabledReport.dependencySkipped.size(), disabledReport.dependencySkipped.toString());
		assertEquals("remote.reason.dependency_install_disabled", disabledReport.dependencySkipped.get(0).reasonKey);
		assertTrue(disabledReport.updated.isEmpty(), disabledReport.updated.toString());
		assertTrue(disabledReport.newDependencies.isEmpty(), disabledReport.newDependencies.toString());
		assertFalse(Files.exists(disabledGame.resolve("mods/Root-2.0.jar")));
		assertFalse(Files.exists(disabledGame.resolve("mods/Dep-1.0.jar")));

		Path enabledGame = temp.resolve("import-enabled");
		GameContext enabledContext = TestFixtures.context(enabledGame);
		BundleImporter.ImportOutcome enabledOutcome = new BundleImporter(enabledContext, updateApi(oldRoot, newRoot, dep), CLOCK).importBundle(exported.bundlePath(), new AutoUpgradeConfig());
		OperationReport enabledReport = enabledOutcome.report();
		assertTrue(enabledReport.failed.isEmpty(), enabledReport.failed.toString());
		assertTrue(enabledReport.dependencySkipped.isEmpty(), enabledReport.dependencySkipped.toString());
		assertTrue(Files.isRegularFile(enabledGame.resolve("mods/Root-2.0.jar")));
		assertTrue(Files.isRegularFile(enabledGame.resolve("mods/Dep-1.0.jar")));
		assertEquals(1, enabledReport.newDependencies.size(), enabledReport.newDependencies.toString());
		assertEquals("mods/Dep-1.0.jar", enabledReport.newDependencies.get(0).path);
		assertEquals("p1 2.0", enabledReport.newDependencies.get(0).detail);
	}
}
