package dev.sinecraft.autoupgrade.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class AutoUpgradeServerConfig {
	private static final Logger LOGGER = Logger.getLogger("autoupgrade");
	private static final long MAX_CONFIG_BYTES = 1024 * 1024;
	public static final String DEFAULT_BIND_ADDRESS = "0.0.0.0";
	public static final int DEFAULT_PORT = 25570;
	public static final String SECRET_ENV = "AUTOUPGRADE_SERVER_SYNC_SECRET";

	public boolean enabled = true;
	public boolean publishOnStart = true;
	public String bindAddress = DEFAULT_BIND_ADDRESS;
	public int port = DEFAULT_PORT;
	public String modpackName = "";
	public List<String> includeDirectories = new ArrayList<>(List.of(
		"mods", "config", "defaultconfigs", "resourcepacks", "shaderpacks", "scripts", "kubejs"
	));
	public List<String> excludePaths = new ArrayList<>();

	public void normalize() {
		if (bindAddress == null || bindAddress.isBlank()) {
			bindAddress = DEFAULT_BIND_ADDRESS;
		}
		if (port < 0 || port > 65535) {
			port = DEFAULT_PORT;
		}
		if (modpackName == null) {
			modpackName = "";
		}
		if (includeDirectories == null) {
			includeDirectories = new ArrayList<>(List.of(
				"mods", "config", "defaultconfigs", "resourcepacks", "shaderpacks", "scripts", "kubejs"
			));
		}
		if (excludePaths == null) {
			excludePaths = new ArrayList<>();
		}
	}

	public static AutoUpgradeServerConfig load(Path configFile, Instant now) {
		if (!Files.exists(configFile)) {
			AutoUpgradeServerConfig defaults = new AutoUpgradeServerConfig();
			save(configFile, defaults);
			return defaults;
		}
		try {
			AutoUpgradeServerConfig config = JsonSupport.read(configFile, AutoUpgradeServerConfig.class, MAX_CONFIG_BYTES);
			config.normalize();
			return config;
		} catch (IOException | RuntimeException e) {
			LOGGER.log(Level.WARNING, "Could not read AutoUpgrade server config; defaults will be used ({0})", e.getClass().getSimpleName());
			try {
				Path corrupt = configFile.resolveSibling(configFile.getFileName() + ".corrupt-" + IoUtils.fileTimestamp(now));
				Files.copy(configFile, corrupt);
			} catch (IOException ignored) {
			}
			AutoUpgradeServerConfig defaults = new AutoUpgradeServerConfig();
			save(configFile, defaults);
			return defaults;
		}
	}

	public static void save(Path configFile, AutoUpgradeServerConfig config) {
		config.normalize();
		try {
			IoUtils.atomicWriteString(configFile, JsonSupport.GSON.toJson(config));
		} catch (IOException e) {
			LOGGER.log(Level.SEVERE, "Could not save AutoUpgrade server config ({0})", e.getClass().getSimpleName());
		}
	}
}
