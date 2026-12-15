package dev.sinecraft.autoupgrade.core;

import java.nio.file.Path;

public record GameContext(
	Path gameDir,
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
	}

	public static GameContext forCurrentInstance(Path gameDir) {
		return new GameContext(
			gameDir,
			AutoUpgradeConstants.MC_VERSION,
			AutoUpgradeConstants.LOADER_VERSION,
			AutoUpgradeConstants.TARGET_JAVA_VERSION,
			AutoUpgradeConstants.RESOURCE_PACK_FORMAT_MAJOR,
			AutoUpgradeConstants.RESOURCE_PACK_FORMAT_MINOR,
			AutoUpgradeConstants.MOD_VERSION,
			AutoUpgradeConstants.USER_AGENT
		);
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
