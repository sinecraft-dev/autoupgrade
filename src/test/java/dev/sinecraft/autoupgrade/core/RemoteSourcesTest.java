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
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RemoteSourcesTest {
	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-15T13:00:00Z"), ZoneOffset.UTC);

	@TempDir
	Path temp;

	private static String modMetadata(String id, String version, String dependsJson) {
		return "{\n"
			+ "  \"schemaVersion\": 1,\n"
			+ "  \"id\": \"" + id + "\",\n"
			+ "  \"version\": \"" + version + "\",\n"
			+ "  \"contact\": {\"sources\": \"https://github.com/example/" + id + "\"},\n"
			+ "  \"depends\": {" + dependsJson + "}\n"
			+ "}\n";
	}

	private static byte[] modJar(Path dir, String name, String id, String version, String dependsJson) throws Exception {
		Path path = dir.resolve(name);
		Map<String, byte[]> entries = new LinkedHashMap<>();
		entries.put("fabric.mod.json", modMetadata(id, version, dependsJson).getBytes(StandardCharsets.UTF_8));
		entries.put("assets/" + id + "/marker.txt", ("marker-" + id + "-" + version).getBytes(StandardCharsets.UTF_8));
		TestFixtures.writeZip(path, entries);
		return Files.readAllBytes(path);
	}

	private static String defaultDepends() {
		return "\"minecraft\": \"~26.4\", \"fabricloader\": \">=0.20.1\", \"java\": \">=25\"";
	}

	private static ModrinthModels.VersionFile versionFile(String source, String filename, String url, byte[] bytes) {
		ModrinthModels.VersionFile file = new ModrinthModels.VersionFile();
		file.filename = filename;
		file.url = url;
		file.source = source;
		file.size = (long) bytes.length;
		file.primary = true;
		HashUtils.Hashes hashes = hashBytes(bytes);
		file.hashes = new ModrinthModels.FileHashes();
		file.hashes.sha1 = hashes.sha1();
		file.hashes.sha256 = hashes.sha256();
		file.hashes.sha512 = hashes.sha512();
		return file;
	}

	private static HashUtils.Hashes hashBytes(byte[] bytes) {
		try {
			Path tempFile = Files.createTempFile("au-hash-", ".bin");
			Files.write(tempFile, bytes);
			HashUtils.Hashes hashes = HashUtils.hash(tempFile);
			Files.deleteIfExists(tempFile);
			return hashes;
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	private static final class FakeGitHubApi implements GitHubApi {
		private static final class ReleaseAsset {
			final String repo;
			final String tag;
			final String versionNumber;
			final String date;
			final boolean prerelease;
			final String filename;
			final byte[] bytes;
			final long releaseId;
			final long assetId;

			ReleaseAsset(String repo, String tag, String versionNumber, String date, boolean prerelease, String filename, byte[] bytes, long releaseId, long assetId) {
				this.repo = repo;
				this.tag = tag;
				this.versionNumber = versionNumber;
				this.date = date;
				this.prerelease = prerelease;
				this.filename = filename;
				this.bytes = bytes;
				this.releaseId = releaseId;
				this.assetId = assetId;
			}
		}

		final List<ReleaseAsset> assets = new ArrayList<>();
		final Map<String, byte[]> downloads = new LinkedHashMap<>();
		long nextReleaseId = 100;
		long nextAssetId = 1000;

		void addAsset(String repo, String tag, String versionNumber, String date, boolean prerelease, String filename, byte[] bytes) {
			ReleaseAsset asset = new ReleaseAsset(repo, tag, versionNumber, date, prerelease, filename, bytes, nextReleaseId++, nextAssetId++);
			assets.add(asset);
			downloads.put("https://github.com/" + repo + "/releases/download/" + tag + "/" + filename, bytes);
		}

		private ModrinthModels.VersionInfo toVersion(ReleaseAsset asset) {
			ModrinthModels.VersionInfo version = new ModrinthModels.VersionInfo();
			version.id = "gh-" + asset.releaseId + "-" + asset.assetId;
			version.projectId = RemoteSources.githubProjectKey(asset.repo);
			version.source = "github";
			version.repo = asset.repo;
			version.versionNumber = asset.versionNumber;
			version.name = asset.versionNumber;
			version.versionType = asset.prerelease ? "beta" : "release";
			version.datePublished = asset.date;
			version.compatibilityText = asset.filename + " " + asset.tag;
			version.files = new ArrayList<>(List.of(versionFile("github", asset.filename, "https://github.com/" + asset.repo + "/releases/download/" + asset.tag + "/" + asset.filename, asset.bytes)));
			return version;
		}

		@Override
		public List<ModrinthModels.VersionInfo> getProjectVersions(String repo) {
			List<ModrinthModels.VersionInfo> result = new ArrayList<>();
			for (ReleaseAsset asset : assets) {
				if (asset.repo.equalsIgnoreCase(repo)) {
					result.add(toVersion(asset));
				}
			}
			return result;
		}

		@Override
		public Optional<ModrinthModels.VersionInfo> findAssetByHash(String repo, BundleKind kind, HashUtils.Hashes localHashes, GameContext sourceContext) {
			for (ReleaseAsset asset : assets) {
				if (!asset.repo.equalsIgnoreCase(repo)) {
					continue;
				}
				ModrinthModels.VersionInfo version = toVersion(asset);
				if (GitHubCompatibility.matches(kind, version.compatibilityText, asset.filename, sourceContext)
					&& HashUtils.verifyHex(version.files.get(0).hashes.sha256, localHashes.sha256())) {
					return Optional.of(version);
				}
			}
			return Optional.empty();
		}

		@Override
		public void downloadFile(ModrinthModels.VersionFile file, Path destination) throws AutoUpgradeException {
			byte[] bytes = downloads.get(file.url);
			if (bytes == null) {
				throw new AutoUpgradeException("remote.reason.download_failed", file.filename);
			}
			try {
				Files.createDirectories(destination.getParent());
				Files.write(destination, bytes);
			} catch (Exception e) {
				throw new AutoUpgradeException("bundle.error.write_failed", e.getClass().getSimpleName());
			}
		}
	}

	private static final class FakeCurseForgeApi implements CurseForgeApi {
		boolean configured = true;
		final Map<Long, ModrinthModels.VersionInfo> fingerprintMatches = new LinkedHashMap<>();
		final Map<String, List<ModrinthModels.VersionInfo>> versionsByMod = new LinkedHashMap<>();
		final Map<String, byte[]> downloads = new LinkedHashMap<>();
		final Map<String, String> slugToMod = new LinkedHashMap<>();
		boolean lookupCalled;

		void addVersion(String modId, String fileId, String versionNumber, String date, String releaseType, String mc, String loader, String kindHint, String filename, byte[] bytes) {
			ModrinthModels.VersionInfo version = new ModrinthModels.VersionInfo();
			version.id = "cf-" + fileId;
			version.projectId = RemoteSources.curseForgeProjectKey(modId);
			version.source = "curseforge";
			version.kindHint = kindHint;
			version.versionNumber = versionNumber;
			version.name = versionNumber;
			version.versionType = releaseType;
			version.datePublished = date;
			version.gameVersions = new ArrayList<>(List.of(mc));
			version.loaders = new ArrayList<>(List.of(loader));
			String url = "https://edge.forgecdn.net/files/" + fileId + "/" + filename;
			ModrinthModels.VersionFile file = versionFile("curseforge", filename, url, bytes);
			file.hashes.sha512 = null;
			file.hashes.sha256 = null;
			version.files = new ArrayList<>(List.of(file));
			downloads.put(url, bytes);
			versionsByMod.computeIfAbsent(modId, key -> new ArrayList<>()).add(version);
		}

		@Override
		public boolean isConfigured() {
			return configured;
		}

		@Override
		public Map<Long, ModrinthModels.VersionInfo> lookupByFingerprints(List<Long> fingerprints) throws AutoUpgradeException {
			lookupCalled = true;
			if (!configured) {
				throw new AutoUpgradeException("remote.reason.curseforge_key_missing", "CURSEFORGE_API_KEY");
			}
			Map<Long, ModrinthModels.VersionInfo> result = new LinkedHashMap<>();
			for (Long fingerprint : fingerprints) {
				ModrinthModels.VersionInfo version = fingerprintMatches.get(fingerprint);
				if (version != null) {
					result.put(fingerprint, version);
				}
			}
			if (result.isEmpty() && !fingerprintMatches.isEmpty() && !fingerprints.isEmpty()) {
				result.put(fingerprints.get(0), fingerprintMatches.values().iterator().next());
			}
			return result;
		}

		@Override
		public List<ModrinthModels.VersionInfo> getProjectVersions(String modId) throws AutoUpgradeException {
			if (!configured) {
				throw new AutoUpgradeException("remote.reason.curseforge_key_missing", "CURSEFORGE_API_KEY");
			}
			return versionsByMod.getOrDefault(modId, List.of());
		}

		@Override
		public Optional<String> findModIdBySlug(String slug) {
			return Optional.ofNullable(slugToMod.get(slug));
		}

		@Override
		public void downloadFile(ModrinthModels.VersionFile file, Path destination) throws AutoUpgradeException {
			byte[] bytes = downloads.get(file.url);
			if (bytes == null) {
				throw new AutoUpgradeException("remote.reason.download_failed", file.filename);
			}
			try {
				Files.createDirectories(destination.getParent());
				Files.write(destination, bytes);
			} catch (Exception e) {
				throw new AutoUpgradeException("bundle.error.write_failed", e.getClass().getSimpleName());
			}
		}
	}

	@Test
	void curseForgeFingerprintMatchesReferenceVectors() throws Exception {
		Path first = temp.resolve("test1.md");
		Files.writeString(first, "# This is the first test file\n", StandardCharsets.UTF_8);
		assertEquals(3608199863L, CurseForgeFingerprint.compute(first));
		Path second = temp.resolve("test2.md");
		Files.writeString(second, "# This is the second test file\n", StandardCharsets.UTF_8);
		assertEquals(3493718775L, CurseForgeFingerprint.compute(second));
	}

	@Test
	void gitHubCompatibilityRequiresVersionLoaderAndKind() {
		GameContext context = TestFixtures.context(temp.resolve("compat"));
		assertTrue(GitHubCompatibility.matches(BundleKind.MOD, "sodium-fabric-0.9.4+mc26.4.jar", "sodium-fabric-0.9.4+mc26.4.jar", context));
		assertFalse(GitHubCompatibility.matches(BundleKind.MOD, "sodium-neoforge-0.9.4+mc26.4.jar", "sodium-neoforge-0.9.4+mc26.4.jar", context));
		assertFalse(GitHubCompatibility.matches(BundleKind.MOD, "Mod-26.4.1.jar", "Mod-26.4.1.jar", context));
		GameContext otherVersion = new GameContext(temp.resolve("legacy"), "fabric", "26.3", "0.20.1", "25", 103, 0, "1.0.0", AutoUpgradeConstants.USER_AGENT);
		assertFalse(GitHubCompatibility.matches(BundleKind.MOD, "Clumps-fabric-26.4-26.4.1.jar", "Clumps-fabric-26.4-26.4.1.jar", otherVersion));
		assertTrue(GitHubCompatibility.matches(BundleKind.MOD, "Clumps-fabric-26.4-26.4.1.jar", "Clumps-fabric-26.4-26.4.1.jar", context));
		assertFalse(GitHubCompatibility.matches(BundleKind.MOD, "iris-fabric-1.10.4+mc26.4-sources.jar", "iris-fabric-1.10.4+mc26.4-sources.jar", context));
		assertFalse(GitHubCompatibility.matches(BundleKind.MOD, "lithium-0.27.0+mc26.4-api.jar mc26.4-0.27.0 Lithium Fabric 26.4", "lithium-0.27.0+mc26.4-api.jar", context));
		assertTrue(GitHubCompatibility.matches(BundleKind.MOD, "lithium-fabric-0.27.0+mc26.4.jar mc26.4-0.27.0 Lithium Fabric 26.4", "lithium-fabric-0.27.0+mc26.4.jar", context));
		assertTrue(GitHubCompatibility.matches(BundleKind.RESOURCEPACK, "FreshAnimations_v1.11.2_26.4.zip", "FreshAnimations_v1.11.2_26.4.zip", context));
		assertFalse(GitHubCompatibility.matches(BundleKind.SHADER, "Complementary_26.4.zip", "Complementary_26.4.zip", context));
		assertTrue(GitHubCompatibility.matches(BundleKind.SHADER, "Complementary_26.4_iris.zip", "Complementary_26.4_iris.zip", context));
	}

	@Test
	void sourceHintsExtractGitHubRepositoryFromFabricMetadata() throws Exception {
		Path jar = temp.resolve("hint.jar");
		TestFixtures.createFabricModJar(jar, "hintmod", "1.0", "~26.4", ">=0.20.1", ">=25");
		assertTrue(SourceHints.githubReposFromJar(jar).isEmpty());
		Path jarWithSource = temp.resolve("hint2.jar");
		Map<String, byte[]> entries = new LinkedHashMap<>();
		entries.put("fabric.mod.json", ("{\"schemaVersion\":1,\"id\":\"hintmod\",\"version\":\"1.0\",\"contact\":{\"sources\":\"https://github.com/ExampleOrg/HintMod.git\",\"issues\":\"https://github.com/ExampleOrg/HintMod/issues\"}}").getBytes(StandardCharsets.UTF_8));
		entries.put("META-INF/neoforge.mods.toml", ("modLoader=\"javafml\"\ndisplayURL=\"https://github.com/OtherOrg/OtherMod\"\n").getBytes(StandardCharsets.UTF_8));
		TestFixtures.writeZip(jarWithSource, entries);
		List<String> repos = SourceHints.githubReposFromJar(jarWithSource);
		assertEquals(List.of("ExampleOrg/HintMod", "OtherOrg/OtherMod"), repos);
		assertEquals(Optional.of("owner/repo"), SourceHints.normalizeRepo("https://github.com/owner/repo/tree/main"));
		assertTrue(SourceHints.normalizeRepo("https://example.com/owner/repo").isEmpty());
	}

	@Test
	void requiredDependencyIdsSkipPlatformAndJarInJarMods() throws Exception {
		Path innerJar = temp.resolve("inner-nested.jar");
		TestFixtures.writeZip(innerJar, "fabric.mod.json", "{\"schemaVersion\":1,\"id\":\"nestedmod\",\"version\":\"1.0.0\"}".getBytes(StandardCharsets.UTF_8));
		byte[] innerBytes = Files.readAllBytes(innerJar);
		Map<String, byte[]> outerEntries = new LinkedHashMap<>();
		String fabricJson = "{\"schemaVersion\":1,\"id\":\"outermod\",\"version\":\"1.0.0\",\"jars\":[{\"file\":\"META-INF/jars/nested.jar\"}],"
			+ "\"depends\":{\"minecraft\":\"~26.4\",\"fabricloader\":\">=0.20.1\",\"java\":\">=25\",\"mixinextras\":\">=0.5.5\",\"nestedmod\":\">=1.0\",\"externaldep\":\">=2.0\"}}";
		outerEntries.put("fabric.mod.json", fabricJson.getBytes(StandardCharsets.UTF_8));
		outerEntries.put("META-INF/jars/nested.jar", innerBytes);
		Path outerJar = temp.resolve("outer.jar");
		TestFixtures.writeZip(outerJar, outerEntries);
		assertEquals(List.of("externaldep"), ModCompatibility.requiredDependencyIds(outerJar));
	}

	@Test
	void versionResolverAcceptsGitHubAndCurseForgeHashModels() {
		GameContext context = TestFixtures.context(temp.resolve("resolver-multi"));
		AutoUpgradeConfig config = new AutoUpgradeConfig();
		ModrinthModels.VersionInfo github = new ModrinthModels.VersionInfo();
		github.id = "gh-1-2";
		github.projectId = "github:owner/repo";
		github.source = "github";
		github.repo = "owner/repo";
		github.compatibilityText = "testmod-fabric-2.0.0+mc26.4.jar v2.0.0";
		github.versionNumber = "2.0.0";
		github.name = "2.0.0";
		github.versionType = "release";
		github.datePublished = "2026-02-01T00:00:00Z";
		ModrinthModels.VersionFile githubFile = new ModrinthModels.VersionFile();
		githubFile.filename = "testmod-fabric-2.0.0+mc26.4.jar";
		githubFile.url = "https://github.com/owner/repo/releases/download/v2.0.0/testmod-fabric-2.0.0+mc26.4.jar";
		githubFile.source = "github";
		githubFile.size = 10L;
		githubFile.primary = true;
		githubFile.hashes = new ModrinthModels.FileHashes();
		githubFile.hashes.sha256 = "a".repeat(64);
		github.files = new ArrayList<>(List.of(githubFile));
		assertTrue(VersionResolver.isCompatible(github, BundleKind.MOD, context, config));
		github.compatibilityText = "testmod-fabric-2.0.0+mc1.21.1.jar v2.0.0";
		githubFile.filename = "testmod-fabric-2.0.0+mc1.21.1.jar";
		assertFalse(VersionResolver.isCompatible(github, BundleKind.MOD, context, config));

		ModrinthModels.VersionInfo curseForge = new ModrinthModels.VersionInfo();
		curseForge.id = "cf-55";
		curseForge.projectId = "curseforge:123";
		curseForge.source = "curseforge";
		curseForge.kindHint = "mod";
		curseForge.versionNumber = "Test Mod 1.2.3";
		curseForge.name = "Test Mod 1.2.3";
		curseForge.versionType = "release";
		curseForge.datePublished = "2026-02-01T00:00:00Z";
		curseForge.gameVersions = new ArrayList<>(List.of("26.4"));
		curseForge.loaders = new ArrayList<>(List.of("fabric"));
		ModrinthModels.VersionFile cfFile = new ModrinthModels.VersionFile();
		cfFile.filename = "testmod-1.2.3.jar";
		cfFile.url = "https://edge.forgecdn.net/files/55/testmod-1.2.3.jar";
		cfFile.source = "curseforge";
		cfFile.size = 10L;
		cfFile.primary = true;
		cfFile.hashes = new ModrinthModels.FileHashes();
		cfFile.hashes.sha1 = "b".repeat(40);
		curseForge.files = new ArrayList<>(List.of(cfFile));
		assertTrue(VersionResolver.isCompatible(curseForge, BundleKind.MOD, context, config));
		curseForge.loaders = new ArrayList<>(List.of("neoforge"));
		assertFalse(VersionResolver.isCompatible(curseForge, BundleKind.MOD, context, config));
	}

	@Test
	void gitHubIsPreferredForExportThenImportedAndUpdatedWithDependencies() throws Exception {
		Path sourceGame = temp.resolve("gh-source");
		GameContext sourceContext = TestFixtures.context(sourceGame);
		byte[] oldRoot = modJar(temp, "old-root.jar", "testmod", "1.0.0", defaultDepends());
		TestFixtures.writeBytes(sourceGame.resolve("mods/testmod-fabric-1.0.0+mc26.4.jar"), oldRoot);

		FakeModrinthApi modrinth = new FakeModrinthApi();
		modrinth.addProject("mrprj", "mod", "Test Mod");
		modrinth.addVersion("mrprj", "mr-v1", "1.0.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "testmod-fabric-1.0.0+mc26.4.jar", oldRoot);
		modrinth.projects.get("mrprj").sourceUrl = "https://github.com/example/testmod";

		FakeGitHubApi github = new FakeGitHubApi();
		github.addAsset("example/testmod", "v1.0.0", "1.0.0", "2026-01-01T00:00:00Z", false, "testmod-fabric-1.0.0+mc26.4.jar", oldRoot);

		RemoteSources sources = new RemoteSources(modrinth, github, new FakeCurseForgeApi());
		BundleExporter.ExportOutcome exported = new BundleExporter(sourceContext, sources, CLOCK).exportBundle(sourceGame.resolve("autoupgrade/bundles/gh.zip"), new AutoUpgradeConfig());
		assertTrue(exported.report().failed.isEmpty(), exported.report().failed.toString());
		assertTrue(exported.report().notes.stream().anyMatch(n -> "report.note.export_github".equals(n.reasonKey) && "1".equals(n.detail)), exported.report().notes.toString());
		BundleManifest manifest = readManifest(exported.bundlePath());
		ManifestEntry entry = manifest.entries.stream().filter(e -> "mod".equals(e.kind)).findFirst().orElseThrow();
		assertEquals("github", entry.source);
		assertNotNull(entry.sourceRef);
		assertEquals("example/testmod", entry.sourceRef.repo);
		assertTrue(entry.modrinth == null);

		// Import into a fresh instance: GitHub is queried, newest compatible release is installed.
		byte[] newRoot = modJar(temp, "new-root.jar", "testmod", "2.0.0", defaultDepends() + ", \"depmod\": \">=1.0\"");
		byte[] dep = modJar(temp, "dep.jar", "depmod", "1.5.0", defaultDepends());
		github.addAsset("example/testmod", "v2.0.0", "2.0.0", "2026-02-01T00:00:00Z", false, "testmod-fabric-2.0.0+mc26.4.jar", newRoot);
		FakeModrinthApi targetModrinth = new FakeModrinthApi();
		targetModrinth.addProject("depprj", "mod", "Dep Mod");
		targetModrinth.addVersion("depprj", "dep-v1", "1.5.0", "release", "2026-02-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "depmod-fabric-1.5.0+mc26.4.jar", dep);
		targetModrinth.projects.get("depprj").slug = "depmod";
		RemoteSources targetSources = new RemoteSources(targetModrinth, github, new FakeCurseForgeApi());
		Path targetGame = temp.resolve("gh-target");
		GameContext targetContext = TestFixtures.context(targetGame);
		AutoUpgradeEngine targetEngine = new AutoUpgradeEngine(targetContext, targetSources, CLOCK);
		OperationReport importReport = targetEngine.importBundle(exported.bundlePath(), new AutoUpgradeConfig());
		assertTrue(importReport.failed.isEmpty(), importReport.failed + " / " + importReport.noCompatible + " / " + importReport.dependencySkipped);
		assertTrue(Files.isRegularFile(targetGame.resolve("mods/testmod-fabric-2.0.0+mc26.4.jar")));
		assertTrue(Files.isRegularFile(targetGame.resolve("mods/depmod-fabric-1.5.0+mc26.4.jar")));
		TrackedEntry rootTracked = targetEngine.loadState().tracked.stream().filter(t -> RemoteSources.isGitHubProject(t.projectId)).findFirst().orElseThrow();
		assertEquals("github", rootTracked.source);
		assertEquals("example/testmod", rootTracked.repo);
		assertEquals("2.0.0", rootTracked.versionNumber);
		TrackedEntry depTracked = targetEngine.loadState().tracked.stream().filter(t -> "depprj".equals(t.projectId)).findFirst().orElseThrow();
		assertEquals("1.5.0", depTracked.versionNumber);
		assertTrue(importReport.newDependencies.stream().anyMatch(i -> "mods/depmod-fabric-1.5.0+mc26.4.jar".equals(i.path)), importReport.newDependencies.toString());

		// Update check finds 3.0.0 on GitHub and replaces the tracked path.
		byte[] newerRoot = modJar(temp, "newer-root.jar", "testmod", "3.0.0", defaultDepends());
		github.addAsset("example/testmod", "v3.0.0", "3.0.0", "2026-03-01T00:00:00Z", false, "testmod-fabric-3.0.0+mc26.4.jar", newerRoot);
		OperationReport updateReport = targetEngine.checkForUpdates(new AutoUpgradeConfig(), false, true);
		assertTrue(updateReport.failed.isEmpty(), updateReport.failed.toString());
		assertTrue(updateReport.updated.stream().anyMatch(i -> "mods/testmod-fabric-2.0.0+mc26.4.jar".equals(i.path) && "3.0.0".equals(i.newVersion)), updateReport.updated.toString());
		assertEquals(new String(newerRoot, StandardCharsets.ISO_8859_1), Files.readString(targetGame.resolve("mods/testmod-fabric-2.0.0+mc26.4.jar"), StandardCharsets.ISO_8859_1));
		assertTrue(targetEngine.loadState().tracked.stream().anyMatch(t -> RemoteSources.isGitHubProject(t.projectId) && "3.0.0".equals(t.versionNumber)));
	}

	@Test
	void gitHubDependencyAutoInstallCanBeDisabled() throws Exception {
		Path sourceGame = temp.resolve("gh-dep-source");
		GameContext sourceContext = TestFixtures.context(sourceGame);
		byte[] oldRoot = modJar(temp, "old-root.jar", "testmod", "1.0.0", defaultDepends());
		TestFixtures.writeBytes(sourceGame.resolve("mods/testmod-fabric-1.0.0+mc26.4.jar"), oldRoot);
		FakeModrinthApi modrinth = new FakeModrinthApi();
		modrinth.addProject("mrprj", "mod", "Test Mod");
		modrinth.addVersion("mrprj", "mr-v1", "1.0.0", "release", "2026-01-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "testmod-fabric-1.0.0+mc26.4.jar", oldRoot);
		FakeGitHubApi github = new FakeGitHubApi();
		github.addAsset("example/testmod", "v1.0.0", "1.0.0", "2026-01-01T00:00:00Z", false, "testmod-fabric-1.0.0+mc26.4.jar", oldRoot);
		byte[] newRoot = modJar(temp, "new-root.jar", "testmod", "2.0.0", defaultDepends() + ", \"depmod\": \">=1.0\"");
		byte[] dep = modJar(temp, "dep.jar", "depmod", "1.5.0", defaultDepends());
		github.addAsset("example/testmod", "v2.0.0", "2.0.0", "2026-02-01T00:00:00Z", false, "testmod-fabric-2.0.0+mc26.4.jar", newRoot);
		FakeModrinthApi targetModrinth = new FakeModrinthApi();
		targetModrinth.addProject("depprj", "mod", "Dep Mod");
		targetModrinth.addVersion("depprj", "dep-v1", "1.5.0", "release", "2026-02-01T00:00:00Z", List.of("fabric"), List.of("26.4"), "depmod-fabric-1.5.0+mc26.4.jar", dep);
		targetModrinth.projects.get("depprj").slug = "depmod";

		BundleExporter.ExportOutcome exported = new BundleExporter(sourceContext, new RemoteSources(modrinth, github, new FakeCurseForgeApi()), CLOCK).exportBundle(sourceGame.resolve("autoupgrade/bundles/gh-dep.zip"), new AutoUpgradeConfig());
		Path targetGame = temp.resolve("gh-dep-target");
		GameContext targetContext = TestFixtures.context(targetGame);
		AutoUpgradeEngine engine = new AutoUpgradeEngine(targetContext, new RemoteSources(targetModrinth, github, new FakeCurseForgeApi()), CLOCK);
		AutoUpgradeConfig config = new AutoUpgradeConfig();
		config.autoInstallRequiredDependencies = false;
		OperationReport report = engine.importBundle(exported.bundlePath(), config);
		assertTrue(report.failed.isEmpty(), report.failed.toString());
		assertEquals(1, report.dependencySkipped.size(), report.dependencySkipped.toString());
		assertEquals("remote.reason.dependency_install_disabled", report.dependencySkipped.get(0).reasonKey);
		assertFalse(Files.exists(targetGame.resolve("mods/testmod-fabric-2.0.0+mc26.4.jar")));
		assertFalse(Files.exists(targetGame.resolve("mods/depmod-fabric-1.5.0+mc26.4.jar")));
		assertTrue(engine.loadState().tracked.isEmpty());
	}

	@Test
	void curseForgeLookupImportUpdateAndMissingKeyFallback() throws Exception {
		Path sourceGame = temp.resolve("cf-source");
		GameContext sourceContext = TestFixtures.context(sourceGame);
		byte[] oldMod = modJar(temp, "cf-old.jar", "cfmod", "1.0.0", defaultDepends());
		TestFixtures.writeBytes(sourceGame.resolve("mods/cfmod-1.0.0.jar"), oldMod);
		long fingerprint = CurseForgeFingerprint.compute(sourceGame.resolve("mods/cfmod-1.0.0.jar"));
		FakeModrinthApi modrinth = new FakeModrinthApi();
		FakeGitHubApi github = new FakeGitHubApi();
		FakeCurseForgeApi curseForge = new FakeCurseForgeApi();
		curseForge.addVersion("12345", "501", "CF Mod 1.0.0", "2026-01-01T00:00:00Z", "release", "26.4", "fabric", "mod", "cfmod-1.0.0.jar", oldMod);
		curseForge.fingerprintMatches.put(fingerprint, curseForge.versionsByMod.get("12345").get(0));
		RemoteSources sources = new RemoteSources(modrinth, github, curseForge);

		BundleExporter.ExportOutcome exported = new BundleExporter(sourceContext, sources, CLOCK).exportBundle(sourceGame.resolve("autoupgrade/bundles/cf.zip"), new AutoUpgradeConfig());
		assertTrue(exported.report().failed.isEmpty(), exported.report().failed.toString());
		assertTrue(exported.report().notes.stream().anyMatch(n -> "report.note.export_curseforge".equals(n.reasonKey) && "1".equals(n.detail)), exported.report().notes.toString());
		BundleManifest manifest = readManifest(exported.bundlePath());
		ManifestEntry entry = manifest.entries.stream().filter(e -> "mod".equals(e.kind)).findFirst().orElseThrow();
		assertEquals("curseforge", entry.source);
		assertEquals("12345", entry.sourceRef.modId);
		assertTrue(curseForge.lookupCalled);

		// Missing key: export falls back to a local blob and reports the missing key.
		FakeCurseForgeApi noKey = new FakeCurseForgeApi();
		noKey.configured = false;
		BundleExporter.ExportOutcome fallback = new BundleExporter(sourceContext, new RemoteSources(modrinth, github, noKey), CLOCK).exportBundle(sourceGame.resolve("autoupgrade/bundles/cf-nokey.zip"), new AutoUpgradeConfig());
		BundleManifest fallbackManifest = readManifest(fallback.bundlePath());
		assertEquals("local", fallbackManifest.entries.stream().filter(e -> "mod".equals(e.kind)).findFirst().orElseThrow().source);
		assertTrue(fallback.report().notes.stream().anyMatch(n -> "report.note.curseforge_key_missing".equals(n.reasonKey)), fallback.report().notes.toString());

		// Import selects newest CurseForge file for the current version and loader, including a required dependency.
		byte[] newMod = modJar(temp, "cf-new.jar", "cfmod", "2.0.0", defaultDepends());
		byte[] depMod = modJar(temp, "cf-dep.jar", "cfdep", "1.0.0", defaultDepends());
		curseForge.addVersion("12345", "502", "CF Mod 2.0.0", "2026-02-01T00:00:00Z", "release", "26.4", "fabric", "mod", "cfmod-2.0.0.jar", newMod);
		curseForge.addVersion("999", "777", "CF Dep 1.0.0", "2026-02-01T00:00:00Z", "release", "26.4", "fabric", "mod", "cfdep-1.0.0.jar", depMod);
		curseForge.versionsByMod.get("12345").get(1).dependencies.add(requiredDependency("curseforge:999"));
		curseForge.addVersion("12345", "503", "CF Mod 2.1.0 Forge", "2026-03-01T00:00:00Z", "release", "26.4", "neoforge", "mod", "cfmod-2.1.0-neoforge.jar", newMod);

		Path targetGame = temp.resolve("cf-target");
		GameContext targetContext = TestFixtures.context(targetGame);
		AutoUpgradeEngine engine = new AutoUpgradeEngine(targetContext, new RemoteSources(new FakeModrinthApi(), github, curseForge), CLOCK);
		OperationReport importReport = engine.importBundle(exported.bundlePath(), new AutoUpgradeConfig());
		assertTrue(importReport.failed.isEmpty(), importReport.failed + " / " + importReport.noCompatible);
		assertTrue(importReport.noCompatible.isEmpty() && importReport.dependencySkipped.isEmpty(), "noCompatible=" + importReport.noCompatible.stream().map(i -> i.name + ":" + i.reasonKey + ":" + i.detail).toList() + " skipped=" + importReport.dependencySkipped.stream().map(i -> i.name + ":" + i.reasonKey + ":" + i.detail).toList() + " updated=" + importReport.updated.stream().map(i -> i.name + ":" + i.reasonKey + ":" + i.detail).toList() + " notes=" + importReport.notes.stream().map(i -> i.reasonKey + ":" + i.detail).toList());
		assertTrue(Files.isRegularFile(targetGame.resolve("mods/cfmod-2.0.0.jar")));
		assertFalse(Files.exists(targetGame.resolve("mods/cfmod-2.1.0-neoforge.jar")));
		assertTrue(Files.isRegularFile(targetGame.resolve("mods/cfdep-1.0.0.jar")));
		assertTrue(importReport.newDependencies.stream().anyMatch(i -> "mods/cfdep-1.0.0.jar".equals(i.path)));
		TrackedEntry tracked = engine.loadState().tracked.stream().filter(t -> RemoteSources.isCurseForgeProject(t.projectId)).findFirst().orElseThrow();
		assertEquals("curseforge", tracked.source);
		assertEquals("12345", tracked.modId);
		assertEquals("502", tracked.fileId);

		// Update check installs a newer Fabric file and keeps the tracked path.
		byte[] newerMod = modJar(temp, "cf-newer.jar", "cfmod", "2.2.0", defaultDepends());
		curseForge.addVersion("12345", "504", "CF Mod 2.2.0", "2026-04-01T00:00:00Z", "release", "26.4", "fabric", "mod", "cfmod-2.2.0.jar", newerMod);
		OperationReport updateReport = engine.checkForUpdates(new AutoUpgradeConfig(), false, true);
		assertTrue(updateReport.failed.isEmpty(), updateReport.failed.toString());
		assertEquals(new String(newerMod, StandardCharsets.ISO_8859_1), Files.readString(targetGame.resolve("mods/cfmod-2.0.0.jar"), StandardCharsets.ISO_8859_1));
		assertTrue(engine.loadState().tracked.stream().anyMatch(t -> RemoteSources.isCurseForgeProject(t.projectId) && "CF Mod 2.2.0".equals(t.versionNumber)));
	}

	private static ModrinthModels.Dependency requiredDependency(String projectId) {
		ModrinthModels.Dependency dependency = new ModrinthModels.Dependency();
		dependency.projectId = projectId;
		dependency.dependencyType = "required";
		return dependency;
	}

	private static BundleManifest readManifest(Path zipFile) throws Exception {
		try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(zipFile.toFile())) {
			var entry = zip.getEntry("manifest.json");
			assertNotNull(entry);
			try (var in = zip.getInputStream(entry)) {
				return JsonSupport.GSON.fromJson(new String(in.readAllBytes(), StandardCharsets.UTF_8), BundleManifest.class);
			}
		}
	}
}
