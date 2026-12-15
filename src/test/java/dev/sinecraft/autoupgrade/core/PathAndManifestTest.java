package dev.sinecraft.autoupgrade.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PathAndManifestTest {
	@TempDir
	Path temp;

	private static final String SHA512 = "a".repeat(128);
	private static final String SHA1 = "b".repeat(40);
	private static final String SHA256 = "c".repeat(64);

	@Test
	void rejectsTraversalAbsoluteAndWindowsAmbiguousPaths() {
		String[] bad = {
			"../evil.txt", "mods/../../evil.jar", "/absolute/path", "C:/Windows/evil", "mods\\evil.jar",
			"mods//evil.jar", "mods/./evil.jar", "mods/evil.jar.", "mods/evil.jar ", "mods/CON.jar",
			"mods/foo:bar.jar", "", "   ", "mods/a\u0000b.jar"
		};
		for (String path : bad) {
			assertThrows(AutoUpgradeException.class, () -> PathSafety.validateRelativePath(path), path);
		}
		assertThrows(AutoUpgradeException.class, () -> PathSafety.validateFileName("../evil.jar"));
		assertThrows(AutoUpgradeException.class, () -> PathSafety.validateBlobPath("blobs/../evil.bin"));
		assertThrows(AutoUpgradeException.class, () -> PathSafety.validateBlobPath("other/file.bin"));
	}

	@Test
	void acceptsNormalRelativePathsAndKeepsResolutionInsideBase() throws Exception {
		assertEquals("mods/My Mod+1.0.jar", PathSafety.validateRelativePath("mods/My Mod+1.0.jar"));
		assertEquals("saves/世界/level.dat", PathSafety.validateRelativePath("saves/世界/level.dat"));
		Path base = temp.resolve("game");
		Path target = PathSafety.resolveUnder(base, "config/nested/settings.json");
		assertTrue(target.startsWith(base.toAbsolutePath().normalize()));
		assertEquals(base.toAbsolutePath().normalize().resolve("config/nested/settings.json"), target);
		assertThrows(AutoUpgradeException.class, () -> PathSafety.resolveUnder(base, "../outside.txt"));
	}

	@Test
	void manifestValidatorAcceptsWellFormedEntries() throws Exception {
		BundleManifest manifest = validManifest();
		assertDoesNotThrow(() -> ManifestValidator.validate(manifest));
		assertEquals("mods/remote.jar", ManifestValidator.destinationKey(manifest.entries.get(0)));
		assertEquals("mods/local.jar", ManifestValidator.destinationKey(manifest.entries.get(1)));
	}

	@Test
	void manifestValidatorRejectsBadFormatPathsUrlsAndDuplicates() {
		BundleManifest wrongFormat = validManifest();
		wrongFormat.format = 99;
		AutoUpgradeException formatError = assertThrows(AutoUpgradeException.class, () -> ManifestValidator.validate(wrongFormat));
		assertEquals("bundle.error.unsupported_format", formatError.reasonKey());

		BundleManifest traversal = validManifest();
		traversal.entries.get(1).path = "mods/../../evil.jar";
		assertEquals("bundle.error.unsafe_path", assertThrows(AutoUpgradeException.class, () -> ManifestValidator.validate(traversal)).reasonKey());

		BundleManifest http = validManifest();
		http.entries.get(0).modrinth.downloadUrl = "http://cdn.modrinth.com/file.jar";
		assertEquals("bundle.error.unsafe_url", assertThrows(AutoUpgradeException.class, () -> ManifestValidator.validate(http)).reasonKey());

		BundleManifest badBlob = validManifest();
		badBlob.entries.get(1).blob = "../outside.bin";
		assertEquals("bundle.error.unsafe_path", assertThrows(AutoUpgradeException.class, () -> ManifestValidator.validate(badBlob)).reasonKey());

		BundleManifest badRemoteName = validManifest();
		badRemoteName.entries.get(0).modrinth.filename = "../remote.jar";
		assertEquals("bundle.error.unsafe_path", assertThrows(AutoUpgradeException.class, () -> ManifestValidator.validate(badRemoteName)).reasonKey());

		BundleManifest missingHash = validManifest();
		missingHash.entries.get(0).modrinth.sha512 = null;
		assertEquals("bundle.error.manifest_invalid", assertThrows(AutoUpgradeException.class, () -> ManifestValidator.validate(missingHash)).reasonKey());

		BundleManifest duplicate = validManifest();
		duplicate.entries.get(1).path = "mods/remote.jar";
		duplicate.entries.get(1).name = "remote.jar";
		assertEquals("bundle.error.manifest_invalid", assertThrows(AutoUpgradeException.class, () -> ManifestValidator.validate(duplicate)).reasonKey());

		BundleManifest rawOutsideRoot = validManifest();
		rawOutsideRoot.entries.get(2).path = "logs/latest.log";
		assertEquals("bundle.error.unsafe_path", assertThrows(AutoUpgradeException.class, () -> ManifestValidator.validate(rawOutsideRoot)).reasonKey());
	}

	@Test
	void httpsPolicyRejectsNonHttpsUserInfoAndCustomPorts() {
		assertDoesNotThrow(() -> ManifestValidator.requireHttpsUrl("https://cdn.modrinth.com/data/x/file.jar"));
		for (String url : List.of("http://cdn.modrinth.com/x.jar", "file:///etc/passwd", "https://user:pass@cdn.modrinth.com/x.jar", "https://cdn.modrinth.com:8443/x.jar", "javascript:alert(1)", "not a url")) {
			assertEquals("bundle.error.unsafe_url", assertThrows(AutoUpgradeException.class, () -> ManifestValidator.requireHttpsUrl(url)).reasonKey(), url);
		}
	}

	private BundleManifest validManifest() {
		BundleManifest manifest = new BundleManifest();
		manifest.bundleId = "bundle-1";
		manifest.createdAt = "2026-12-15T00:00:00Z";
		manifest.source = new BundleManifest.SourceInfo();
		manifest.source.minecraft = "26.4";
		manifest.source.loader = "fabric";
		manifest.source.loaderVersion = "0.20.1";
		manifest.source.java = "25";
		manifest.entries = new ArrayList<>();

		ManifestEntry remote = new ManifestEntry();
		remote.kind = "mod";
		remote.name = "remote.jar";
		remote.source = "modrinth";
		remote.path = "mods/remote.jar";
		remote.sha1 = SHA1;
		remote.sha512 = SHA512;
		remote.size = 10L;
		remote.modrinth = new BundleManifest.ModrinthRef();
		remote.modrinth.projectId = "proj1234";
		remote.modrinth.versionId = "ver12345";
		remote.modrinth.versionNumber = "1.0";
		remote.modrinth.name = "Remote Mod";
		remote.modrinth.downloadUrl = "https://cdn.modrinth.com/data/proj1234/versions/ver12345/remote.jar";
		remote.modrinth.filename = "remote.jar";
		remote.modrinth.sha1 = SHA1;
		remote.modrinth.sha512 = SHA512;
		manifest.entries.add(remote);

		ManifestEntry local = new ManifestEntry();
		local.kind = "mod";
		local.name = "local.jar";
		local.source = "local";
		local.path = "mods/local.jar";
		local.blob = "blobs/abc.bin";
		local.sha1 = SHA1;
		local.sha512 = SHA512;
		local.sha256 = SHA256;
		local.size = 10L;
		manifest.entries.add(local);

		ManifestEntry options = new ManifestEntry();
		options.kind = "options";
		options.name = "options.txt";
		options.source = "raw";
		options.path = "options.txt";
		options.sha1 = SHA1;
		options.sha512 = SHA512;
		options.size = 10L;
		manifest.entries.add(options);
		return manifest;
	}
}
