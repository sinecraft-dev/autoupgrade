package dev.sinecraft.autoupgrade.core;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModCompatibilityTest {
	@TempDir
	Path temp;

	private GameContext context() {
		return TestFixtures.context(temp.resolve("game"));
	}

	@Test
	void acceptsFabricJarWithCompatibleConstraints() throws Exception {
		Path jar = temp.resolve("good.jar");
		TestFixtures.createFabricModJar(jar, "goodmod", "1.2.3", "~26.4", ">=0.20.1", ">=25");
		ModCompatibility.Result result = ModCompatibility.inspectJar(jar, context());
		assertTrue(result.compatible());
		assertEquals("goodmod", result.modId());
		assertEquals("1.2.3", result.version());
	}

	@Test
	void rejectsIncompatibleMinecraftLoaderAndJava() throws Exception {
		Path mc = temp.resolve("mc.jar");
		TestFixtures.createFabricModJar(mc, "mcmod", "1", "~26.3", ">=0.20.1", ">=25");
		ModCompatibility.Result mcResult = ModCompatibility.inspectJar(mc, context());
		assertFalse(mcResult.compatible());
		assertEquals("local.reason.mc_constraint", mcResult.reasonKey());

		Path loader = temp.resolve("loader.jar");
		TestFixtures.createFabricModJar(loader, "loadermod", "1", "~26.4", ">=99.0.0", ">=25");
		assertEquals("local.reason.loader_constraint", ModCompatibility.inspectJar(loader, context()).reasonKey());

		Path java = temp.resolve("java.jar");
		TestFixtures.createFabricModJar(java, "javamod", "1", "~26.4", ">=0.20.1", ">=26");
		assertEquals("local.reason.java_constraint", ModCompatibility.inspectJar(java, context()).reasonKey());
	}

	@Test
	void missingAndCorruptMetadataAreUnverifiableAndDisabled() throws Exception {
		Path missing = temp.resolve("missing.jar");
		TestFixtures.writeZip(missing, "readme.txt", "no metadata".getBytes(StandardCharsets.UTF_8));
		assertEquals("local.reason.metadata_missing", ModCompatibility.inspectJar(missing, context()).reasonKey());

		Path corrupt = temp.resolve("corrupt.jar");
		TestFixtures.writeZip(corrupt, "fabric.mod.json", "{not json".getBytes(StandardCharsets.UTF_8));
		assertEquals("local.reason.metadata_corrupt", ModCompatibility.inspectJar(corrupt, context()).reasonKey());

		Path notZip = temp.resolve("notzip.jar");
		TestFixtures.write(notZip, "definitely not a zip");
		assertEquals("local.reason.metadata_corrupt", ModCompatibility.inspectJar(notZip, context()).reasonKey());
	}

	@Test
	void missingAnyRequiredConstraintDisablesLocalMod() throws Exception {
		Path jar = temp.resolve("missing-depends.jar");
		TestFixtures.writeZip(jar, "fabric.mod.json", "{\"schemaVersion\":1,\"id\":\"x\",\"version\":\"1\",\"depends\":{\"minecraft\":\"~26.4\"}}".getBytes(StandardCharsets.UTF_8));
		ModCompatibility.Result result = ModCompatibility.inspectJar(jar, context());
		assertFalse(result.compatible());
		assertEquals("local.reason.missing_constraint", result.reasonKey());
		assertTrue(result.detail().contains("fabricloader"));

		Path noDepends = temp.resolve("no-depends.jar");
		TestFixtures.writeZip(noDepends, "fabric.mod.json", "{\"schemaVersion\":1,\"id\":\"x\",\"version\":\"1\"}".getBytes(StandardCharsets.UTF_8));
		assertEquals("local.reason.missing_constraint", ModCompatibility.inspectJar(noDepends, context()).reasonKey());
	}

	@Test
	void arrayConstraintsActAsAlternatives() throws Exception {
		Path jar = temp.resolve("array.jar");
		String json = "{\"schemaVersion\":1,\"id\":\"arraymod\",\"version\":\"1\",\"depends\":{\"minecraft\":[\"~26.3\",\"~26.4\"],\"fabricloader\":\">=0.20.1\",\"java\":[\">=21\",\">=25\"]}}";
		TestFixtures.writeZip(jar, "fabric.mod.json", json.getBytes(StandardCharsets.UTF_8));
		assertTrue(ModCompatibility.inspectJar(jar, context()).compatible());
	}

	@Test
	void readsQuiltMetadataWhenFabricMetadataIsAbsent() throws Exception {
		Path jar = temp.resolve("quilt.jar");
		TestFixtures.createQuiltModJar(jar, "quiltmod", "2.0", ">=26.4 <26.5", ">=0.20.0", ">=25");
		ModCompatibility.Result result = ModCompatibility.inspectJar(jar, context());
		assertTrue(result.compatible());
		assertEquals("quiltmod", result.modId());

		Path bad = temp.resolve("quilt-bad.jar");
		String json = "{\"schema_version\":1,\"quilt_loader\":{\"id\":\"qbad\",\"version\":\"1\",\"depends\":[{\"id\":\"minecraft\",\"versions\":\"~26.4\"}]}}";
		TestFixtures.writeZip(bad, "quilt.mod.json", json.getBytes(StandardCharsets.UTF_8));
		assertEquals("local.reason.missing_constraint", ModCompatibility.inspectJar(bad, context()).reasonKey());
	}

	@Test
	void readsModIdAndRealJarVersionFromFabricAndQuiltMetadata() throws Exception {
		Path fabric = temp.resolve("meta-fabric.jar");
		TestFixtures.createFabricModJar(fabric, "sodium", "0.9.4+mc26.4", "26.4.x", ">=0.20.1", ">=25");
		ModCompatibility.ModMetadata fabricMeta = ModCompatibility.readModMetadataLenient(fabric).orElseThrow();
		assertEquals("sodium", fabricMeta.modId());
		assertEquals("0.9.4+mc26.4", fabricMeta.version());
		assertEquals("sodium", ModCompatibility.readModIdLenient(fabric).orElseThrow());

		Path quilt = temp.resolve("meta-quilt.jar");
		TestFixtures.createQuiltModJar(quilt, "quiltmod", "2.1.0+quilt", "26.4.x", ">=0.20.0", ">=25");
		ModCompatibility.ModMetadata quiltMeta = ModCompatibility.readModMetadataLenient(quilt).orElseThrow();
		assertEquals("quiltmod", quiltMeta.modId());
		assertEquals("2.1.0+quilt", quiltMeta.version());

		Path noVersion = temp.resolve("meta-no-version.jar");
		TestFixtures.writeZip(noVersion, "fabric.mod.json", "{\"schemaVersion\":1,\"id\":\"noversionmod\"}".getBytes(StandardCharsets.UTF_8));
		ModCompatibility.ModMetadata noVersionMeta = ModCompatibility.readModMetadataLenient(noVersion).orElseThrow();
		assertEquals("noversionmod", noVersionMeta.modId());
		assertTrue(noVersionMeta.version() == null);
		assertTrue(noVersionMeta.modId() != null && noVersionMeta.version() == null);

		Path corrupt = temp.resolve("meta-corrupt.jar");
		TestFixtures.writeZip(corrupt, "fabric.mod.json", "{broken".getBytes(StandardCharsets.UTF_8));
		assertTrue(ModCompatibility.readModMetadataLenient(corrupt).isEmpty());
		assertTrue(ModCompatibility.readModMetadataLenient(temp.resolve("meta-absent.jar")).isEmpty());
	}

	@Test
	void directFabricEvaluationRejectsInvalidConstraintSyntax() {
		var root = JsonParser.parseString("{\"id\":\"bad\",\"version\":\"1\",\"depends\":{\"minecraft\":\">>26.4\",\"fabricloader\":\"*\",\"java\":\"*\"}}").getAsJsonObject();
		ModCompatibility.Result result = ModCompatibility.evaluateFabric(root, context());
		assertFalse(result.compatible());
		assertEquals("local.reason.invalid_constraint", result.reasonKey());
	}
}
