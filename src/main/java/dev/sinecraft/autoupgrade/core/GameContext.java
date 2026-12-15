package dev.sinecraft.autoupgrade.core;

import java.nio.file.Path;
import java.util.Locale;

public record GameContext(
	Path gameDir,
	String loaderName,
	String minecraftVersion,
	String loaderVersion,
	String javaVersion,
	int resourcePackFormatMajor,
	int resourcePackFormatMinor,
	String modVersion,
	String userAgent
) {
	public GameContext {
		gameDir = gameDir.toAbsolutePath().normalize();
		loaderName = normalizeLoaderName(loaderName);
	}

	public static String normalizeLoaderName(String loaderName) {
		if (loaderName == null || loaderName.isBlank()) {
			return AutoUpgradeConstants.LOADER;
		}
		return loaderName.trim().toLowerCase(Locale.ROOT);
	}

	public static GameContext forCurrentInstance(Path gameDir) {
		return forCurrentInstance(gameDir, AutoUpgradeConstants.LOADER, AutoUpgradeConstants.LOADER_VERSION);
	}

	public static GameContext forCurrentInstance(Path gameDir, String loaderName, String loaderVersion) {
		return new GameContext(
			gameDir,
			normalizeLoaderName(loaderName),
			PlatformInfo.minecraftVersion(),
			loaderVersion,
			PlatformInfo.javaVersion(),
			PlatformInfo.resourcePackFormatMajor(),
			PlatformInfo.resourcePackFormatMinor(),
			PlatformInfo.modVersion(),
			AutoUpgradeConstants.USER_AGENT
		);
	}

	public boolean isFabric() {
		return AutoUpgradeConstants.LOADER_FABRIC.equals(loaderName);
	}

	public boolean isNeoForge() {
		return AutoUpgradeConstants.LOADER_NEOFORGE.equals(loaderName);
	}

	public boolean isForge() {
		return AutoUpgradeConstants.LOADER_FORGE.equals(loaderName);
	}

	public Path autoupgradeDir() {
		return gameDir.resolve(AutoUpgradeConstants.MOD_ID);
	}

	public Path configFile() {
		return gameDir.resolve("config").resolve(AutoUpgradeConstants.MOD_ID + ".json");
	}

	public Path bundlesDir() {
		return autoupgradeDir().resolve("bundles");
	}

	public Path stagingDir() {
		return autoupgradeDir().resolve("staging");
	}

	public Path backupsDir() {
		return autoupgradeDir().resolve("backups");
	}

	public Path stateFile() {
		return autoupgradeDir().resolve("state.json");
	}

	public Path reportsDir() {
		return autoupgradeDir().resolve("reports");
	}

	public Path lastReportFile() {
		return reportsDir().resolve("last-report.json");
	}

	public String resourceFormatLabel() {
		return resourcePackFormatMajor + "." + resourcePackFormatMinor;
	}
}
