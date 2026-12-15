package dev.sinecraft.autoupgrade.core;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OptionsAndShaderTest {
	@Test
	void filtersEnabledResourcePacksAndIncompatibleList() {
		String options = "version:4770\nresourcePacks:[\"vanilla\",\"fabric\",\"file/Old.zip\",\"file/Good.zip\"]\nincompatibleResourcePacks:[\"file/Old.zip\",\"file/Good.zip\"]\nlang:en_us\n";
		OptionsTxt.FilterResult result = OptionsTxt.filterResourcePacks(options, id -> !id.equals("file/Old.zip"));
		assertFalse(result.malformed());
		assertEquals(List.of("vanilla", "fabric", "file/Good.zip"), result.kept());
		assertEquals(List.of("file/Old.zip"), result.removed());
		assertTrue(result.content().contains("resourcePacks:[\"vanilla\",\"fabric\",\"file/Good.zip\"]"));
		assertTrue(result.content().contains("incompatibleResourcePacks:[\"file/Good.zip\"]"));
		assertTrue(result.content().contains("lang:en_us"));
	}

	@Test
	void removesEveryFilePackWhenNoneAreCompatible() {
		String options = "resourcePacks:[\"vanilla\",\"file/A.zip\",\"file/B.zip\"]\n";
		OptionsTxt.FilterResult result = OptionsTxt.filterResourcePacks(options, id -> !id.startsWith("file/"));
		assertEquals(List.of("vanilla"), result.kept());
		assertEquals(List.of("file/A.zip", "file/B.zip"), result.removed());
	}

	@Test
	void malformedResourcePacksLineBecomesEmptyAndIsReported() {
		String options = "resourcePacks:not-json\nfov:0.5\n";
		OptionsTxt.FilterResult result = OptionsTxt.filterResourcePacks(options, id -> true);
		assertTrue(result.malformed());
		assertTrue(result.content().startsWith("resourcePacks:[]\n"));
		assertTrue(result.content().contains("fov:0.5"));
		assertTrue(result.kept().isEmpty());
	}

	@Test
	void optionsWithoutResourcePacksAreUntouched() {
		String options = "fov:0.5\nlang:zh_cn\n";
		OptionsTxt.FilterResult result = OptionsTxt.filterResourcePacks(options, id -> false);
		assertEquals(options, result.content());
		assertFalse(result.malformed());
	}

	@Test
	void extractsOnlyFilePackIds() {
		assertEquals("MyPack.zip", OptionsTxt.resourcePackFileName("file/MyPack.zip"));
		assertEquals(null, OptionsTxt.resourcePackFileName("vanilla"));
		assertEquals(null, OptionsTxt.resourcePackFileName("file/"));
		assertEquals(null, OptionsTxt.resourcePackFileName(null));
	}

	@Test
	void clearsOnlyShaderSelectionThatReferencesLocalShader() {
		String properties = "shaderPack=Local.zip\nshadowDistance=12.0\nenabled=true\n";
		ShaderConfigSanitizer.Result result = ShaderConfigSanitizer.sanitize(properties, Set.of("Local.zip"));
		assertEquals(List.of("shaderPack"), result.clearedKeys());
		assertTrue(result.content().startsWith("shaderPack=\n"));
		assertTrue(result.content().contains("shadowDistance=12.0"));
		assertFalse(result.content().contains("Local.zip"));
	}

	@Test
	void keepsRemoteShaderSelectionAndHandlesQuotedPaths() {
		String properties = "shaderPack=\"shaderpacks/Remote.zip\"\nshaderPackName=\"Local.zip\"\n";
		ShaderConfigSanitizer.Result result = ShaderConfigSanitizer.sanitize(properties, Set.of("local.zip"));
		assertEquals(List.of("shaderPackName"), result.clearedKeys());
		assertTrue(result.content().contains("shaderPack=\"shaderpacks/Remote.zip\""));
		assertTrue(result.content().contains("shaderPackName="));
	}

	@Test
	void noLocalShadersLeavesPropertiesUntouched() {
		String properties = "shaderPack=Local.zip\n";
		ShaderConfigSanitizer.Result result = ShaderConfigSanitizer.sanitize(properties, Set.of());
		assertEquals(properties, result.content());
		assertTrue(result.clearedKeys().isEmpty());
	}
}
