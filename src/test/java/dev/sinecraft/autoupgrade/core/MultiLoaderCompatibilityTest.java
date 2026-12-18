package dev.sinecraft.autoupgrade.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MultiLoaderCompatibilityTest {
	@TempDir
	Path temp;

	private GameContext context(String loader, String loaderVersion) {
		return GameContext.forCurrentInstance(temp.resolve("game"), loader, loaderVersion);
	}

	private GameContext contextFor(String loader, String minecraft, String loaderVersion, String java, int resourceFormat) {
		return new GameContext(temp.resolve("game"), loader, minecraft, loaderVersion, java, resourceFormat, 0, "1.0.0", AutoUpgradeConstants.USER_AGENT);
	}

	@Test
	void normalizesLoaderNamesAndBuildsLoaderSpecificContexts() {
		GameContext fabric = GameContext.forCurrentInstance(temp, null, "0.20.1");
		assertEquals("fabric", fabric.loaderName());
		assertTrue(fabric.isFabric());
		GameContext neo = GameContext.forCurrentInstance(temp, " NeoForge ", "26.4.0.31-beta");
		assertEquals("neoforge", neo.loaderName());
		assertTrue(neo.isNeoForge());
		assertEquals("26.4.0.31-beta", neo.loaderVersion());
		GameContext forge = GameContext.forCurrentInstance(temp, "Forge", "67.0.2");
		assertEquals("forge", forge.loaderName());
		assertTrue(forge.isForge());
	}

	@Test
	void acceptsNeoForgeJarWithCompatibleMavenRanges() throws Exception {
		Path jar = temp.resolve("neomod.jar");
		TestFixtures.createNeoForgeModJar(jar, "neomod", "2.1.0", "[26.4]", "[26.4.0.25-beta,)");
		GameContext neo = context("neoforge", "26.4.0.31-beta");
		ModCompatibility.Result result = ModCompatibility.inspectJar(jar, neo);
		assertTrue(result.compatible());
		assertEquals("neomod", result.modId());
		assertEquals("2.1.0", result.version());
	}

	@Test
	void rejectsNeoForgeJarWithIncompatibleMinecraftOrLoaderRangeOrMissingConstraint() throws Exception {
		GameContext neo = context("neoforge", "26.4.0.31-beta");
		Path oldMc = temp.resolve("neo-old-mc.jar");
		TestFixtures.createNeoForgeModJar(oldMc, "neomod", "1.0.0", "[26.3,26.4)", "[26.4.0.25-beta,)");
		assertEquals("local.reason.mc_constraint", ModCompatibility.inspectJar(oldMc, neo).reasonKey());

		Path newerLoader = temp.resolve("neo-new-loader.jar");
		TestFixtures.createNeoForgeModJar(newerLoader, "neomod", "1.0.0", "[26.4]", "[26.4.0.40-beta,)");
		assertEquals("local.reason.loader_constraint", ModCompatibility.inspectJar(newerLoader, neo).reasonKey());

		Path missingLoader = temp.resolve("neo-missing-loader.jar");
		TestFixtures.writeZip(missingLoader, "META-INF/neoforge.mods.toml",
			TestFixtures.neoForgeMetadata("neomod", "1.0.0", "[26.4]", "[26.4.0.25-beta,)", false).getBytes(StandardCharsets.UTF_8));
		ModCompatibility.Result missing = ModCompatibility.inspectJar(missingLoader, neo);
		assertFalse(missing.compatible());
		assertEquals("local.reason.missing_constraint", missing.reasonKey());
		assertTrue(missing.detail().contains("neoforge"));
	}

	@Test
	void acceptsForgeJarWithTemplateRangeAndMandatoryFlag() throws Exception {
		Path jar = temp.resolve("forgemod.jar");
		TestFixtures.createForgeModJar(jar, "forgemod", "3.0.1", "[26.4,27.1,)", "[67,)");
		GameContext forge = context("forge", "67.0.2");
		ModCompatibility.Result result = ModCompatibility.inspectJar(jar, forge);
		assertTrue(result.compatible());
		assertEquals("forgemod", result.modId());
		assertEquals("3.0.1", result.version());

		Path oldMc = temp.resolve("forge-old-mc.jar");
		TestFixtures.createForgeModJar(oldMc, "forgemod", "1.0.0", "[1.20.1]", "[47,)");
		assertEquals("local.reason.mc_constraint", ModCompatibility.inspectJar(oldMc, forge).reasonKey());

		Path newerLoader = temp.resolve("forge-new-loader.jar");
		TestFixtures.createForgeModJar(newerLoader, "forgemod", "1.0.0", "[26.4]", "[68,)");
		assertEquals("local.reason.loader_constraint", ModCompatibility.inspectJar(newerLoader, forge).reasonKey());

		Path optionalLoader = temp.resolve("forge-optional-loader.jar");
		TestFixtures.writeZip(optionalLoader, "META-INF/mods.toml",
			TestFixtures.forgeMetadata("forgemod", "1.0.0", "[26.4]", "[67,)", false).getBytes(StandardCharsets.UTF_8));
		assertEquals("local.reason.missing_constraint", ModCompatibility.inspectJar(optionalLoader, forge).reasonKey());
	}

	@Test
	void rejectsJarsBuiltForAnotherLoader() throws Exception {
		Path fabricJar = temp.resolve("fabric.jar");
		TestFixtures.createFabricModJar(fabricJar, "fabricmod", "1.0", "~26.4", ">=0.20.1", ">=25");
		Path neoJar = temp.resolve("neo.jar");
		TestFixtures.createNeoForgeModJar(neoJar, "neomod", "1.0", "[26.4]", "[26.4.0.25-beta,)");
		Path forgeJar = temp.resolve("forge.jar");
		TestFixtures.createForgeModJar(forgeJar, "forgemod", "1.0", "[26.4,27.1,)", "[67,)");

		assertEquals("local.reason.wrong_loader", ModCompatibility.inspectJar(fabricJar, context("neoforge", "26.4.0.31-beta")).reasonKey());
		assertEquals("local.reason.wrong_loader", ModCompatibility.inspectJar(fabricJar, context("forge", "67.0.2")).reasonKey());
		assertEquals("local.reason.wrong_loader", ModCompatibility.inspectJar(neoJar, context("forge", "67.0.2")).reasonKey());
		assertEquals("local.reason.wrong_loader", ModCompatibility.inspectJar(neoJar, context("fabric", "0.20.1")).reasonKey());
		assertEquals("local.reason.wrong_loader", ModCompatibility.inspectJar(forgeJar, context("fabric", "0.20.1")).reasonKey());
		assertEquals("local.reason.wrong_loader", ModCompatibility.inspectJar(forgeJar, context("neoforge", "26.4.0.31-beta")).reasonKey());
	}

	@Test
	void rejectsMalformedIncompleteOrInvalidTomlMetadata() throws Exception {
		GameContext neo = context("neoforge", "26.4.0.31-beta");
		Path corrupt = temp.resolve("neo-corrupt.jar");
		TestFixtures.writeZip(corrupt, "META-INF/neoforge.mods.toml", "[[mods]]\nmodId=\"broken\n".getBytes(StandardCharsets.UTF_8));
		assertEquals("local.reason.metadata_corrupt", ModCompatibility.inspectJar(corrupt, neo).reasonKey());

		Path noMods = temp.resolve("neo-no-mods.jar");
		TestFixtures.writeZip(noMods, "META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\nlicense=\"MIT\"\n".getBytes(StandardCharsets.UTF_8));
		assertEquals("local.reason.metadata_invalid", ModCompatibility.inspectJar(noMods, neo).reasonKey());

		Path missingRange = temp.resolve("neo-missing-range.jar");
		TestFixtures.writeZip(missingRange, "META-INF/neoforge.mods.toml",
			TestFixtures.neoForgeMetadata("neomod", "1.0", "", "[26.4.0.25-beta,)", true).getBytes(StandardCharsets.UTF_8));
		assertEquals("local.reason.missing_constraint", ModCompatibility.inspectJar(missingRange, neo).reasonKey());

		Path invalidRange = temp.resolve("neo-invalid-range.jar");
		TestFixtures.writeZip(invalidRange, "META-INF/neoforge.mods.toml",
			TestFixtures.neoForgeMetadata("neomod", "1.0", ">>26.4", "[26.4.0.25-beta,)", true).getBytes(StandardCharsets.UTF_8));
		assertEquals("local.reason.invalid_constraint", ModCompatibility.inspectJar(invalidRange, neo).reasonKey());

		Path noMetadata = temp.resolve("neo-no-metadata.jar");
		TestFixtures.writeZip(noMetadata, "readme.txt", "no metadata".getBytes(StandardCharsets.UTF_8));
		assertEquals("local.reason.metadata_missing", ModCompatibility.inspectJar(noMetadata, neo).reasonKey());
	}

	@Test
	void readsModMetadataFromTomlJarsIncludingManifestVersionPlaceholder() throws Exception {
		Path neoJar = temp.resolve("neo.jar");
		TestFixtures.createNeoForgeModJar(neoJar, "jei", "19.2.0.100", "[26.4]", "[26.4.0.25-beta,)");
		ModCompatibility.ModMetadata neoMeta = ModCompatibility.readModMetadataLenient(neoJar).orElseThrow();
		assertEquals("jei", neoMeta.modId());
		assertEquals("19.2.0.100", neoMeta.version());
		assertEquals("jei", ModCompatibility.readModIdLenient(neoJar).orElseThrow());

		Path forgeJar = temp.resolve("forge.jar");
		Map<String, byte[]> entries = new LinkedHashMap<>();
		entries.put("META-INF/mods.toml", TestFixtures.forgeMetadata("create", "${file.jarVersion}", "[26.4,27.1,)", "[67,)", true).getBytes(StandardCharsets.UTF_8));
		entries.put("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nImplementation-Version: 6.0.7\r\n\r\n".getBytes(StandardCharsets.UTF_8));
		TestFixtures.writeZip(forgeJar, entries);
		ModCompatibility.ModMetadata forgeMeta = ModCompatibility.readModMetadataLenient(forgeJar).orElseThrow();
		assertEquals("create", forgeMeta.modId());
		assertEquals("6.0.7", forgeMeta.version());
	}

	@Test
	void mavenRangesMatchForgeAndNeoForgeBoundaries() {
		assertTrue(MavenVersionRange.matches("[26.4]", "26.4"));
		assertFalse(MavenVersionRange.matches("[26.4]", "26.4.0.31-beta"));
		assertTrue(MavenVersionRange.matches("[26.4,27.1,)", "26.4"));
		assertTrue(MavenVersionRange.matches("[26.4,27.1)", "26.4"));
		assertFalse(MavenVersionRange.matches("[26.4,27.1)", "27.1"));
		assertTrue(MavenVersionRange.matches("[26.4,27.1]", "27.1"));
		assertTrue(MavenVersionRange.matches("[26.4.0.25-beta,)", "26.4.0.31-beta"));
		assertFalse(MavenVersionRange.matches("[26.4.0.32-beta,)", "26.4.0.31-beta"));
		assertTrue(MavenVersionRange.matches("[67,)", "67.0.2"));
		assertTrue(MavenVersionRange.matches("(,67.0.2]", "67.0.2"));
		assertFalse(MavenVersionRange.matches("(,67.0.2)", "67.0.2"));
		assertTrue(MavenVersionRange.matches("[1.20.1,1.21),[26.4,)", "26.4"));
		assertFalse(MavenVersionRange.matches("26.3", "26.4"));
		assertTrue(MavenVersionRange.matches("26.4", "26.4"));
		assertTrue(MavenVersionRange.matches("*", "26.4"));
		assertThrows(IllegalArgumentException.class, () -> MavenVersionRange.matches("", "26.4"));
		assertThrows(IllegalArgumentException.class, () -> MavenVersionRange.matches("[26.4", "26.4"));
		assertThrows(IllegalArgumentException.class, () -> MavenVersionRange.matches("[]", "26.4"));
		assertThrows(IllegalArgumentException.class, () -> MavenVersionRange.matches("[26.4,26.5,26.6]", "26.4"));
	}

	@Test
	void platformModMetadataDeclaresCompatibleDependencies() throws Exception {
		ModsToml.Parsed neo = ModsToml.parse(Files.readString(Path.of("platforms/neoforge/26.4/src/main/resources/META-INF/neoforge.mods.toml")));
		assertEquals("autoupgrade", neo.primaryMod().orElseThrow().modId());
		assertEquals("1.0.0", neo.primaryMod().orElseThrow().version());
		assertTrue(neo.requiredDependencies("autoupgrade").stream().anyMatch(dep ->
			"neoforge".equals(dep.modId()) && MavenVersionRange.matches(dep.versionRange(), "26.4.0.31-beta")));
		assertTrue(neo.requiredDependencies("autoupgrade").stream().anyMatch(dep ->
			"minecraft".equals(dep.modId()) && MavenVersionRange.matches(dep.versionRange(), "26.4")));

		ModsToml.Parsed forge = ModsToml.parse(Files.readString(Path.of("platforms/forge/26.4/src/main/resources/META-INF/mods.toml")));
		assertEquals("autoupgrade", forge.primaryMod().orElseThrow().modId());
		assertEquals("1.0.0", forge.primaryMod().orElseThrow().version());
		assertTrue(forge.requiredDependencies("autoupgrade").stream().anyMatch(dep ->
			"forge".equals(dep.modId()) && MavenVersionRange.matches(dep.versionRange(), "67.0.2")));
		assertTrue(forge.requiredDependencies("autoupgrade").stream().anyMatch(dep ->
			"minecraft".equals(dep.modId()) && MavenVersionRange.matches(dep.versionRange(), "26.4")));
	}

	@Test
	void tomlParserHandlesQuotedHashesCommentsAndLiteralStrings() {
		String toml = "license=\"MIT\" # comment\n" +
			"[[mods]]\n" +
			"modId='literalmod' # trailing comment\n" +
			"version=\"1.0.0+mc26.4\"\n" +
			"description='''line one # not a comment\nline two'''\n" +
			"[[dependencies.literalmod]]\n" +
			"modId=\"neoforge\"\n" +
			"type=\"optional\"\n" +
			"versionRange=\"[1,)\"\n" +
			"[[dependencies.literalmod]]\n" +
			"modId=\"minecraft\"\n" +
			"type=\"required\"\n" +
			"versionRange=\"[26.4]\"\n";
		ModsToml.Parsed parsed = ModsToml.parse(toml);
		assertEquals("literalmod", parsed.primaryMod().orElseThrow().modId());
		assertEquals("1.0.0+mc26.4", parsed.primaryMod().orElseThrow().version());
		assertEquals(1, parsed.requiredDependencies("literalmod").size());
		assertEquals("minecraft", parsed.requiredDependencies("literalmod").get(0).modId());
		assertEquals("minecraft", parsed.requiredDependencies("LITERALMOD").get(0).modId());
	}

	@Test
	void legacyOpenEndedRangesDoNotMatchNewVersionEra() throws Exception {
		GameContext neo264 = context("neoforge", "26.4.0.31-beta");
		Path legacyMc = temp.resolve("legacy-open-mc.jar");
		TestFixtures.writeZip(legacyMc, "META-INF/neoforge.mods.toml",
			TestFixtures.neoForgeMetadata("legacymod", "1.0.0", "[1.21.1,)", "[26.4.0.25-beta,)", true).getBytes(StandardCharsets.UTF_8));
		ModCompatibility.Result mcResult = ModCompatibility.inspectJar(legacyMc, neo264);
		assertFalse(mcResult.compatible());
		assertEquals("local.reason.mc_constraint", mcResult.reasonKey());

		Path legacyLoader = temp.resolve("legacy-loader.jar");
		TestFixtures.writeZip(legacyLoader, "META-INF/neoforge.mods.toml",
			TestFixtures.neoForgeMetadata("legacymod", "1.0.0", "[26.4]", "[21.1.0,)", true).getBytes(StandardCharsets.UTF_8));
		ModCompatibility.Result loaderResult = ModCompatibility.inspectJar(legacyLoader, neo264);
		assertFalse(loaderResult.compatible());
		assertEquals("local.reason.loader_constraint", loaderResult.reasonKey());

		assertTrue(MavenVersionRange.matchesInEra("[26.4,27.1,)", "26.4", 26));
		assertFalse(MavenVersionRange.matchesInEra("[1.21.1,)", "26.4", 26));
		assertFalse(MavenVersionRange.matchesInEra("[26.4,27.1)", "1.21.1", 26));
		assertFalse(MavenVersionRange.matchesInEra("*", "26.4", 26));
		assertTrue(MavenVersionRange.matchesInEra("[26.4.0.25-beta,)", "26.4.0.31-beta", 26));
		assertFalse(MavenVersionRange.matchesInEra("[21.1.0,)", "47.1.106", 40));
		assertTrue(MavenVersionRange.matchesInEra("[47.1.106,)", "47.1.106", 40));
	}

	@Test
	void neoForgeOneTwentyOneAcceptsLegacyForgeDependencyId() throws Exception {
		GameContext neo1201 = contextFor("neoforge", "1.20.1", "47.1.106", "17", 15);
		Path jar = temp.resolve("neo1201.jar");
		String toml = "modLoader=\"javafml\"\nlicense=\"MIT\"\n[[mods]]\nmodId=\"neomod\"\nversion=\"2.0.0\"\n" +
			"[[dependencies.neomod]]\nmodId=\"forge\"\nmandatory=true\nversionRange=\"[47.1.106,)\"\n" +
			"[[dependencies.neomod]]\nmodId=\"minecraft\"\nmandatory=true\nversionRange=\"[1.20.1,1.21)\"\n";
		TestFixtures.writeZip(jar, "META-INF/mods.toml", toml.getBytes(StandardCharsets.UTF_8));
		ModCompatibility.Result result = ModCompatibility.inspectJar(jar, neo1201);
		assertTrue(result.compatible());
		assertEquals("neomod", result.modId());
		assertEquals("2.0.0", result.version());

		GameContext forge264 = context("forge", "67.0.2");
		Path neoforgeOnly = temp.resolve("neo-only.jar");
		TestFixtures.createNeoForgeModJar(neoforgeOnly, "neomod", "1.0.0", "[26.4]", "[26.4.0.25-beta,)");
		assertEquals("local.reason.wrong_loader", ModCompatibility.inspectJar(neoforgeOnly, forge264).reasonKey());
		assertEquals("local.reason.mc_constraint", ModCompatibility.inspectJar(jar, forge264).reasonKey());
	}

	@Test
	void resolvesVersionPlaceholderFromManifestInTomlMetadata() throws Exception {
		Path jar = temp.resolve("placeholder.jar");
		Map<String, byte[]> entries = new LinkedHashMap<>();
		entries.put("META-INF/neoforge.mods.toml", TestFixtures.neoForgeMetadata("iris", "${version}", "[26.4]", "[26.4.0.25-beta,)", true).getBytes(StandardCharsets.UTF_8));
		entries.put("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nImplementation-Version: 1.10.4+mc26.4\r\n\r\n".getBytes(StandardCharsets.UTF_8));
		TestFixtures.writeZip(jar, entries);
		ModCompatibility.ModMetadata metadata = ModCompatibility.readModMetadataLenient(jar).orElseThrow();
		assertEquals("iris", metadata.modId());
		assertEquals("1.10.4+mc26.4", metadata.version());
		assertTrue(ModCompatibility.inspectJar(jar, context("neoforge", "26.4.0.31-beta")).compatible());
	}

	@Test
	void prefersResolvedTomlVersionOverUnresolvedFabricPlaceholder() throws Exception {
		Path jar = temp.resolve("multi-loader.jar");
		Map<String, byte[]> entries = new LinkedHashMap<>();
		entries.put("fabric.mod.json", "{\"schemaVersion\":1,\"id\":\"iris\",\"version\":\"${version}\"}".getBytes(StandardCharsets.UTF_8));
		entries.put("META-INF/neoforge.mods.toml", TestFixtures.neoForgeMetadata("iris", "1.10.4+mc1.21.11", "[1.21.3,)", "[21.3.9-beta,)", true).getBytes(StandardCharsets.UTF_8));
		TestFixtures.writeZip(jar, entries);
		ModCompatibility.ModMetadata metadata = ModCompatibility.readModMetadataLenient(jar).orElseThrow();
		assertEquals("iris", metadata.modId());
		assertEquals("1.10.4+mc1.21.11", metadata.version());
	}
}
