package dev.sinecraft.autoupgrade.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class TestFixtures {
	private TestFixtures() {
	}

	public static void write(Path path, String content) throws IOException {
		Files.createDirectories(path.getParent());
		Files.writeString(path, content, StandardCharsets.UTF_8);
	}

	public static void writeBytes(Path path, byte[] content) throws IOException {
		Files.createDirectories(path.getParent());
		Files.write(path, content);
	}

	public static void writeZip(Path path, Map<String, byte[]> entries) throws IOException {
		Files.createDirectories(path.getParent());
		try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(path), StandardCharsets.UTF_8)) {
			for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
				zip.putNextEntry(new ZipEntry(entry.getKey()));
				zip.write(entry.getValue());
				zip.closeEntry();
			}
		}
	}

	public static void writeZip(Path path, String entryName, byte[] data) throws IOException {
		Map<String, byte[]> entries = new LinkedHashMap<>();
		entries.put(entryName, data);
		writeZip(path, entries);
	}

	public static byte[] writeZipAndRead(Path path, String entryName, byte[] data) throws IOException {
		writeZip(path, entryName, data);
		return Files.readAllBytes(path);
	}

	public static String fabricMetadata(String id, String version, String minecraft, String loader, String java) {
		return "{\n" +
			"  \"schemaVersion\": 1,\n" +
			"  \"id\": \"" + id + "\",\n" +
			"  \"version\": \"" + version + "\",\n" +
			"  \"depends\": {\n" +
			"    \"minecraft\": \"" + minecraft + "\",\n" +
			"    \"fabricloader\": \"" + loader + "\",\n" +
			"    \"java\": \"" + java + "\"\n" +
			"  }\n" +
			"}\n";
	}

	public static byte[] createFabricModJar(Path path, String id, String version, String minecraft, String loader, String java) throws IOException {
		byte[] metadata = fabricMetadata(id, version, minecraft, loader, java).getBytes(StandardCharsets.UTF_8);
		Map<String, byte[]> entries = new LinkedHashMap<>();
		entries.put("fabric.mod.json", metadata);
		entries.put("assets/" + id + "/marker.txt", ("marker-" + id + "-" + version).getBytes(StandardCharsets.UTF_8));
		writeZip(path, entries);
		return Files.readAllBytes(path);
	}

	public static byte[] createQuiltModJar(Path path, String id, String version, String minecraft, String loader, String java) throws IOException {
		String metadata = "{\n" +
			"  \"schema_version\": 1,\n" +
			"  \"quilt_loader\": {\n" +
			"    \"group\": \"test\",\n" +
			"    \"id\": \"" + id + "\",\n" +
			"    \"version\": \"" + version + "\",\n" +
			"    \"depends\": [\n" +
			"      {\"id\": \"minecraft\", \"versions\": \"" + minecraft + "\"},\n" +
			"      {\"id\": \"fabricloader\", \"versions\": \"" + loader + "\"},\n" +
			"      {\"id\": \"java\", \"versions\": \"" + java + "\"}\n" +
			"    ]\n" +
			"  }\n" +
			"}\n";
		Map<String, byte[]> entries = new LinkedHashMap<>();
		entries.put("quilt.mod.json", metadata.getBytes(StandardCharsets.UTF_8));
		entries.put("marker.txt", ("quilt-" + id + "-" + version).getBytes(StandardCharsets.UTF_8));
		writeZip(path, entries);
		return Files.readAllBytes(path);
	}

	public static String neoForgeMetadata(String id, String version, String minecraftRange, String neoRange, boolean includeNeoDependency) {
		StringBuilder toml = new StringBuilder();
		toml.append("modLoader=\"javafml\"\n");
		toml.append("loaderVersion=\"[4,)\"\n");
		toml.append("license=\"MIT\"\n\n");
		toml.append("[[mods]] # mandatory\n");
		toml.append("modId=\"").append(id).append("\"\n");
		toml.append("version=\"").append(version).append("\"\n");
		toml.append("displayName=\"Test NeoForge Mod\"\n");
		toml.append("description='''\n");
		toml.append("Multi-line description with = and # characters.\n");
		toml.append("'''\n\n");
		if (includeNeoDependency) {
			toml.append("[[dependencies.").append(id).append("]]\n");
			toml.append("    modId=\"neoforge\"\n");
			toml.append("    type=\"required\"\n");
			toml.append("    versionRange=\"").append(neoRange).append("\"\n");
			toml.append("    ordering=\"NONE\"\n");
			toml.append("    side=\"BOTH\"\n\n");
		}
		toml.append("[[dependencies.").append(id).append("]]\n");
		toml.append("    modId=\"minecraft\"\n");
		toml.append("    type=\"required\"\n");
		toml.append("    versionRange=\"").append(minecraftRange).append("\"\n");
		toml.append("    ordering=\"NONE\"\n");
		toml.append("    side=\"BOTH\"\n");
		return toml.toString();
	}

	public static byte[] createNeoForgeModJar(Path path, String id, String version, String minecraftRange, String neoRange) throws IOException {
		return createTomlModJar(path, "META-INF/neoforge.mods.toml", neoForgeMetadata(id, version, minecraftRange, neoRange, true), id, version);
	}

	public static String forgeMetadata(String id, String version, String minecraftRange, String forgeRange, boolean forgeMandatory) {
		StringBuilder toml = new StringBuilder();
		toml.append("modLoader=\"javafml\"\n");
		toml.append("loaderVersion=\"[67,)\"\n");
		toml.append("license=\"MIT\"\n\n");
		toml.append("[[mods]]\n");
		toml.append("modId=\"").append(id).append("\"\n");
		toml.append("version=\"").append(version).append("\"\n");
		toml.append("displayName=\"Test Forge Mod\"\n");
		toml.append("description='''Forge test mod.'''\n\n");
		toml.append("[[dependencies.").append(id).append("]]\n");
		toml.append("    modId=\"forge\"\n");
		toml.append("    mandatory=").append(forgeMandatory).append("\n");
		toml.append("    versionRange=\"").append(forgeRange).append("\"\n");
		toml.append("    ordering=\"NONE\"\n");
		toml.append("    side=\"BOTH\"\n\n");
		toml.append("[[dependencies.").append(id).append("]]\n");
		toml.append("    modId=\"minecraft\"\n");
		toml.append("    mandatory=true\n");
		toml.append("    versionRange=\"").append(minecraftRange).append("\"\n");
		toml.append("    ordering=\"NONE\"\n");
		toml.append("    side=\"BOTH\"\n");
		return toml.toString();
	}

	public static byte[] createForgeModJar(Path path, String id, String version, String minecraftRange, String forgeRange) throws IOException {
		return createTomlModJar(path, "META-INF/mods.toml", forgeMetadata(id, version, minecraftRange, forgeRange, true), id, version);
	}

	private static byte[] createTomlModJar(Path path, String metadataEntry, String metadata, String id, String version) throws IOException {
		Map<String, byte[]> entries = new LinkedHashMap<>();
		entries.put(metadataEntry, metadata.getBytes(StandardCharsets.UTF_8));
		entries.put("assets/" + id + "/marker.txt", ("marker-" + id + "-" + version).getBytes(StandardCharsets.UTF_8));
		writeZip(path, entries);
		return Files.readAllBytes(path);
	}

	public static byte[] createResourcePackZip(Path path, String packJson) throws IOException {
		Map<String, byte[]> entries = new LinkedHashMap<>();
		entries.put("pack.mcmeta", ("{\"pack\": " + packJson + "}").getBytes(StandardCharsets.UTF_8));
		entries.put("assets/minecraft/test.txt", ("pack-" + packJson).getBytes(StandardCharsets.UTF_8));
		writeZip(path, entries);
		return Files.readAllBytes(path);
	}

	public static GameContext context(Path gameDir) {
		return GameContext.forCurrentInstance(gameDir);
	}
}
