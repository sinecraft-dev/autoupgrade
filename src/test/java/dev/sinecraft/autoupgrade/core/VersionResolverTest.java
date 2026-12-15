package dev.sinecraft.autoupgrade.core;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionResolverTest {
	private static final GameContext CONTEXT = TestFixtures.context(Path.of("build", "test-tmp", "resolver"));

	private static ModrinthModels.VersionInfo version(String id, String number, String type, String date, List<String> loaders, List<String> games) {
		ModrinthModels.VersionInfo version = new ModrinthModels.VersionInfo();
		version.id = id;
		version.projectId = "proj1234";
		version.versionNumber = number;
		version.name = "Test " + number;
		version.versionType = type;
		version.datePublished = date;
		version.loaders = loaders;
		version.gameVersions = games;
		ModrinthModels.VersionFile file = new ModrinthModels.VersionFile();
		file.filename = "test-" + number + ".jar";
		file.url = "https://cdn.modrinth.com/data/proj1234/versions/" + id + "/" + file.filename;
		file.primary = true;
		file.hashes = new ModrinthModels.FileHashes();
		file.hashes.sha512 = "a".repeat(128);
		file.hashes.sha1 = "b".repeat(40);
		version.files = List.of(file);
		return version;
	}

	private static AutoUpgradeConfig config(UpdateChannel channel) {
		AutoUpgradeConfig config = new AutoUpgradeConfig();
		config.updateChannel = channel;
		return config;
	}

	@Test
	void filtersByGameVersionLoaderAndChannel() {
		AutoUpgradeConfig release = config(UpdateChannel.RELEASE);
		ModrinthModels.VersionInfo oldGame = version("v-old", "1.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.3"));
		ModrinthModels.VersionInfo forge = version("v-forge", "2.0", "release", "2026-01-02T00:00:00Z", List.of("forge"), List.of("26.4"));
		ModrinthModels.VersionInfo beta = version("v-beta", "3.0", "beta", "2026-01-03T00:00:00Z", List.of("fabric"), List.of("26.4"));
		ModrinthModels.VersionInfo releaseOk = version("v-rel", "2.5", "release", "2026-01-04T00:00:00Z", List.of("fabric", "quilt"), List.of("26.4", "26.3"));
		assertFalse(VersionResolver.isCompatible(oldGame, BundleKind.MOD, CONTEXT, release));
		assertFalse(VersionResolver.isCompatible(forge, BundleKind.MOD, CONTEXT, release));
		assertFalse(VersionResolver.isCompatible(beta, BundleKind.MOD, CONTEXT, release));
		assertTrue(VersionResolver.isCompatible(beta, BundleKind.MOD, CONTEXT, config(UpdateChannel.BETA)));
		assertTrue(VersionResolver.isCompatible(releaseOk, BundleKind.MOD, CONTEXT, release));
		ModrinthModels.VersionInfo alpha = version("v-alpha", "4.0", "alpha", "2026-01-05T00:00:00Z", List.of("fabric"), List.of("26.4"));
		assertFalse(VersionResolver.isCompatible(alpha, BundleKind.MOD, CONTEXT, config(UpdateChannel.BETA)));
	}

	@Test
	void usesKindSpecificLoaders() {
		AutoUpgradeConfig release = config(UpdateChannel.RELEASE);
		ModrinthModels.VersionInfo pack = version("v-pack", "1.0", "release", "2026-01-01T00:00:00Z", List.of("minecraft"), List.of("26.4"));
		ModrinthModels.VersionInfo shader = version("v-sh", "1.0", "release", "2026-01-01T00:00:00Z", List.of("iris", "optifine"), List.of("26.4"));
		assertTrue(VersionResolver.isCompatible(pack, BundleKind.RESOURCEPACK, CONTEXT, release));
		assertFalse(VersionResolver.isCompatible(pack, BundleKind.MOD, CONTEXT, release));
		assertTrue(VersionResolver.isCompatible(shader, BundleKind.SHADER, CONTEXT, release));
		assertFalse(VersionResolver.isCompatible(shader, BundleKind.MOD, CONTEXT, release));
		assertFalse(VersionResolver.isCompatible(pack, BundleKind.SHADER, CONTEXT, release));
	}

	@Test
	void filtersModsByCurrentLoader() {
		AutoUpgradeConfig release = config(UpdateChannel.RELEASE);
		Path base = Path.of("build", "test-tmp", "resolver-multiloader");
		GameContext neo = GameContext.forCurrentInstance(base.resolve("neo"), "neoforge", "26.4.0.31-beta");
		GameContext forge = GameContext.forCurrentInstance(base.resolve("forge"), "forge", "67.0.2");
		ModrinthModels.VersionInfo fabricVersion = version("v-fabric", "1.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"));
		ModrinthModels.VersionInfo neoVersion = version("v-neo", "1.0", "release", "2026-01-01T00:00:00Z", List.of("neoforge"), List.of("26.4"));
		ModrinthModels.VersionInfo forgeVersion = version("v-forge", "1.0", "release", "2026-01-01T00:00:00Z", List.of("forge"), List.of("26.4"));
		assertTrue(VersionResolver.isCompatible(neoVersion, BundleKind.MOD, neo, release));
		assertFalse(VersionResolver.isCompatible(forgeVersion, BundleKind.MOD, neo, release));
		assertFalse(VersionResolver.isCompatible(fabricVersion, BundleKind.MOD, neo, release));
		assertTrue(VersionResolver.isCompatible(forgeVersion, BundleKind.MOD, forge, release));
		assertFalse(VersionResolver.isCompatible(neoVersion, BundleKind.MOD, forge, release));
		assertFalse(VersionResolver.isCompatible(fabricVersion, BundleKind.MOD, forge, release));
		ModrinthModels.VersionInfo pack = version("v-pack", "1.0", "release", "2026-01-01T00:00:00Z", List.of("minecraft", "fabric"), List.of("26.4"));
		assertTrue(VersionResolver.isCompatible(pack, BundleKind.RESOURCEPACK, neo, release));
		assertTrue(VersionResolver.isCompatible(pack, BundleKind.RESOURCEPACK, forge, release));
		assertFalse(VersionResolver.isCompatible(pack, BundleKind.MOD, neo, release));
		assertFalse(VersionResolver.isCompatible(pack, BundleKind.MOD, forge, release));
	}

	@Test
	void selectsNewestCompatibleVersionByDateThenVersion() {
		ModrinthModels.VersionInfo a = version("a", "2.0", "release", "2026-01-02T00:00:00Z", List.of("fabric"), List.of("26.4"));
		ModrinthModels.VersionInfo b = version("b", "1.9", "release", "2026-01-03T00:00:00Z", List.of("fabric"), List.of("26.4"));
		ModrinthModels.VersionInfo c = version("c", "3.0", "beta", "2026-01-04T00:00:00Z", List.of("fabric"), List.of("26.4"));
		Optional<ModrinthModels.VersionInfo> best = VersionResolver.selectBest(List.of(a, b, c), BundleKind.MOD, CONTEXT, config(UpdateChannel.RELEASE));
		assertTrue(best.isPresent());
		assertEquals("b", best.get().id);

		ModrinthModels.VersionInfo x = version("x", "2.0", "release", "2026-01-05T00:00:00Z", List.of("fabric"), List.of("26.4"));
		ModrinthModels.VersionInfo y = version("y", "2.1", "release", "2026-01-05T00:00:00Z", List.of("fabric"), List.of("26.4"));
		assertEquals("y", VersionResolver.selectBest(List.of(x, y), BundleKind.MOD, CONTEXT, config(UpdateChannel.RELEASE)).orElseThrow().id);
	}

	@Test
	void skipsVersionsWhoseFilesAreNotSafelyDownloadable() {
		ModrinthModels.VersionInfo bad = version("bad", "1.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"));
		bad.files.get(0).url = "http://cdn.modrinth.com/file.jar";
		ModrinthModels.VersionInfo good = version("good", "0.9", "release", "2025-12-01T00:00:00Z", List.of("fabric"), List.of("26.4"));
		assertEquals("good", VersionResolver.selectBest(List.of(bad, good), BundleKind.MOD, CONTEXT, config(UpdateChannel.RELEASE)).orElseThrow().id);
	}

	@Test
	void updateComparisonDoesNotDowngradeOrReinstallSameVersion() {
		TrackedEntry tracked = new TrackedEntry();
		tracked.projectId = "proj1234";
		tracked.versionId = "v2";
		tracked.versionNumber = "2.0";
		tracked.datePublished = "2026-02-01T00:00:00Z";

		ModrinthModels.VersionInfo same = version("v2", "2.0", "release", "2026-02-01T00:00:00Z", List.of("fabric"), List.of("26.4"));
		assertFalse(VersionResolver.isUpdateAvailable(same, tracked));
		ModrinthModels.VersionInfo older = version("v1", "1.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"));
		assertFalse(VersionResolver.isUpdateAvailable(older, tracked));
		ModrinthModels.VersionInfo newer = version("v3", "3.0", "release", "2026-03-01T00:00:00Z", List.of("fabric"), List.of("26.4"));
		assertTrue(VersionResolver.isUpdateAvailable(newer, tracked));
		ModrinthModels.VersionInfo sameVersionNumber = version("v2-rebuild", "2.0", "release", "2026-03-01T00:00:00Z", List.of("fabric"), List.of("26.4"));
		assertFalse(VersionResolver.isUpdateAvailable(sameVersionNumber, tracked));
	}
}
