package dev.sinecraft.autoupgrade.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HashAndHttpParsingTest {
	@TempDir
	Path temp;

	@Test
	void computesKnownDigests() throws Exception {
		Path file = temp.resolve("abc.txt");
		Files.writeString(file, "abc", StandardCharsets.UTF_8);
		HashUtils.Hashes hashes = HashUtils.hash(file);
		assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", hashes.sha1());
		assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hashes.sha256());
		assertEquals("ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a2192992a274fc1a836ba3c23a3feebbd454d4423643ce80e2a9ac94fa54ca49f", hashes.sha512());
		assertEquals(3, hashes.size());
		assertTrue(HashUtils.verifyHex(hashes.sha512().toUpperCase(), hashes.sha512()));
		assertFalse(HashUtils.verifyHex("0".repeat(128), hashes.sha512()));
		assertFalse(HashUtils.isHex("xyz", 3));
	}

	@Test
	void parsesModrinthVersionJsonWithSnakeCaseFields() throws Exception {
		String json = """
			[{
			  "id": "ver12345",
			  "project_id": "proj1234",
			  "version_number": "0.169.4+26.4",
			  "name": "Fabric API",
			  "version_type": "release",
			  "date_published": "2026-12-08T10:00:00Z",
			  "game_versions": ["26.4"],
			  "loaders": ["fabric"],
			  "dependencies": [
			    {"version_id": null, "project_id": "dep12345", "file_name": null, "dependency_type": "required"},
			    {"version_id": "opt12345", "project_id": "optproj1", "dependency_type": "optional"}
			  ],
			  "files": [{
			    "filename": "fabric-api.jar",
			    "url": "https://cdn.modrinth.com/data/proj1234/versions/ver12345/fabric-api.jar",
			    "hashes": {"sha1": "aaaa", "sha512": "bbbb", "sha256": "cccc"},
			    "size": 1234,
			    "primary": true,
			    "file_type": "release"
			  }]
			}]
			""";
		List<ModrinthModels.VersionInfo> versions = ModrinthHttpClient.parseVersionList(json.getBytes(StandardCharsets.UTF_8));
		assertEquals(1, versions.size());
		ModrinthModels.VersionInfo version = versions.get(0);
		assertEquals("ver12345", version.id);
		assertEquals("proj1234", version.projectId);
		assertEquals("0.169.4+26.4", version.versionNumber);
		assertEquals("release", version.versionType);
		assertEquals("2026-12-08T10:00:00Z", version.datePublished);
		assertEquals(List.of("26.4"), version.gameVersions);
		assertEquals(List.of("fabric"), version.loaders);
		assertEquals(2, version.dependencies.size());
		assertEquals("required", version.dependencies.get(0).dependencyType);
		assertEquals("dep12345", version.dependencies.get(0).projectId);
		assertEquals("opt12345", version.dependencies.get(1).versionId);
		assertEquals("fabric-api.jar", version.files.get(0).filename);
		assertEquals("aaaa", version.files.get(0).hashes.sha1);
		assertEquals(1234L, version.files.get(0).size);
		assertTrue(version.files.get(0).primary);
	}

	@Test
	void manifestJsonRoundTrips() {
		BundleManifest manifest = new BundleManifest();
		manifest.bundleId = "id";
		manifest.createdAt = "2026-12-15T00:00:00Z";
		ManifestEntry entry = new ManifestEntry();
		entry.kind = "mod";
		entry.name = "x.jar";
		entry.source = "local";
		entry.path = "mods/x.jar";
		entry.blob = "blobs/x.bin";
		entry.sha512 = "a".repeat(128);
		manifest.entries.add(entry);
		String json = JsonSupport.GSON.toJson(manifest);
		BundleManifest parsed = JsonSupport.GSON.fromJson(json, BundleManifest.class);
		assertEquals("id", parsed.bundleId);
		assertEquals("mods/x.jar", parsed.entries.get(0).path);
		assertEquals("blobs/x.bin", parsed.entries.get(0).blob);
	}
}
