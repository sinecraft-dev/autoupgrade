package dev.sinecraft.autoupgrade.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ResourcePackCompatibilityTest {
	@TempDir
	Path temp;

	private GameContext context() {
		return TestFixtures.context(temp.resolve("game"));
	}

	private ResourcePackCompatibility.State stateOfZip(String zipName, String packJson) throws Exception {
		Path zip = temp.resolve(zipName);
		TestFixtures.createResourcePackZip(zip, packJson);
		return ResourcePackCompatibility.inspect(zip, context()).state();
	}

	@Test
	void checksPackFormatForCurrent26_4() throws Exception {
		assertEquals(ResourcePackCompatibility.State.COMPATIBLE, stateOfZip("ok.zip", "{\"pack_format\":104,\"description\":\"ok\"}"));
		assertEquals(ResourcePackCompatibility.State.INCOMPATIBLE, stateOfZip("old.zip", "{\"pack_format\":103,\"description\":\"old\"}"));
		assertEquals(ResourcePackCompatibility.State.UNVERIFIABLE, stateOfZip("missing.zip", "{\"description\":\"no format\"}"));
	}

	@Test
	void supportsSupportedFormatsAsObjectAndArray() throws Exception {
		assertEquals(ResourcePackCompatibility.State.COMPATIBLE, stateOfZip("range-object.zip", "{\"pack_format\":100,\"supported_formats\":{\"min_inclusive\":100,\"max_inclusive\":110}}"));
		assertEquals(ResourcePackCompatibility.State.INCOMPATIBLE, stateOfZip("range-array.zip", "{\"pack_format\":104,\"supported_formats\":[105,110]}"));
		assertEquals(ResourcePackCompatibility.State.COMPATIBLE, stateOfZip("range-array2.zip", "{\"pack_format\":999,\"supported_formats\":[104,104]}"));
		assertEquals(ResourcePackCompatibility.State.UNVERIFIABLE, stateOfZip("range-bad.zip", "{\"pack_format\":104,\"supported_formats\":[110,100]}"));
		assertEquals(ResourcePackCompatibility.State.UNVERIFIABLE, stateOfZip("range-malformed.zip", "{\"pack_format\":104,\"supported_formats\":\"nope\"}"));
	}

	@Test
	void supportsNewMinMaxFormatFields() throws Exception {
		assertEquals(ResourcePackCompatibility.State.COMPATIBLE, stateOfZip("new-int.zip", "{\"min_format\":104,\"max_format\":104}"));
		assertEquals(ResourcePackCompatibility.State.COMPATIBLE, stateOfZip("new-array.zip", "{\"min_format\":[104,0],\"max_format\":[104,0]}"));
		assertEquals(ResourcePackCompatibility.State.COMPATIBLE, stateOfZip("new-range.zip", "{\"min_format\":[103,9],\"max_format\":[104,0]}"));
		assertEquals(ResourcePackCompatibility.State.INCOMPATIBLE, stateOfZip("new-high.zip", "{\"min_format\":[105,0],\"max_format\":[110,0]}"));
		assertEquals(ResourcePackCompatibility.State.UNVERIFIABLE, stateOfZip("new-one-sided.zip", "{\"min_format\":104}"));
		assertEquals(ResourcePackCompatibility.State.UNVERIFIABLE, stateOfZip("new-reversed.zip", "{\"min_format\":105,\"max_format\":104}"));
	}

	@Test
	void unreadableOrMissingMetadataIsUnverifiable() throws Exception {
		Path noMeta = temp.resolve("nometa.zip");
		TestFixtures.writeZip(noMeta, "assets/minecraft/a.txt", "x".getBytes(StandardCharsets.UTF_8));
		assertEquals(ResourcePackCompatibility.State.UNVERIFIABLE, ResourcePackCompatibility.inspect(noMeta, context()).state());

		Path badZip = temp.resolve("bad.zip");
		TestFixtures.write(badZip, "not a zip");
		assertEquals(ResourcePackCompatibility.State.UNVERIFIABLE, ResourcePackCompatibility.inspect(badZip, context()).state());

		Path badJson = temp.resolve("badjson.zip");
		TestFixtures.writeZip(badJson, "pack.mcmeta", "{oops".getBytes(StandardCharsets.UTF_8));
		assertEquals(ResourcePackCompatibility.State.UNVERIFIABLE, ResourcePackCompatibility.inspect(badJson, context()).state());
		assertEquals(ResourcePackCompatibility.State.UNVERIFIABLE, ResourcePackCompatibility.inspect(temp.resolve("absent.zip"), context()).state());
	}

	@Test
	void inspectsDirectoryPacksToo() throws Exception {
		Path dir = temp.resolve("folder-pack");
		TestFixtures.write(dir.resolve("pack.mcmeta"), "{\"pack\":{\"pack_format\":104}}");
		assertEquals(ResourcePackCompatibility.State.COMPATIBLE, ResourcePackCompatibility.inspect(dir, context()).state());
		Files.writeString(dir.resolve("pack.mcmeta"), "{\"pack\":{\"pack_format\":50}}", StandardCharsets.UTF_8);
		assertEquals(ResourcePackCompatibility.State.INCOMPATIBLE, ResourcePackCompatibility.inspect(dir, context()).state());
	}
}
