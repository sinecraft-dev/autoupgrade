package dev.sinecraft.autoupgrade.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class ConfigStore {
	private static final Logger LOGGER = Logger.getLogger("autoupgrade");
	private static final long MAX_CONFIG_BYTES = 1024 * 1024;

	private ConfigStore() {
	}

	public static AutoUpgradeConfig load(Path configFile, Instant now) {
		if (!Files.exists(configFile)) {
			AutoUpgradeConfig defaults = new AutoUpgradeConfig();
			save(configFile, defaults);
			return defaults;
		}
		try {
			AutoUpgradeConfig config = JsonSupport.read(configFile, AutoUpgradeConfig.class, MAX_CONFIG_BYTES);
			config.normalize();
			return config;
		} catch (IOException | RuntimeException e) {
			LOGGER.log(Level.WARNING, "Could not read AutoUpgrade config; defaults will be used ({0})", e.getClass().getSimpleName());
			try {
				Path corrupt = configFile.resolveSibling(configFile.getFileName() + ".corrupt-" + IoUtils.fileTimestamp(now));
				Files.copy(configFile, corrupt);
			} catch (IOException ignored) {
			}
			AutoUpgradeConfig defaults = new AutoUpgradeConfig();
			save(configFile, defaults);
			return defaults;
		}
	}

	public static void save(Path configFile, AutoUpgradeConfig config) {
		config.normalize();
		try {
			IoUtils.atomicWriteString(configFile, JsonSupport.GSON.toJson(config));
		} catch (IOException e) {
			LOGGER.log(Level.SEVERE, "Could not save AutoUpgrade config ({0})", e.getClass().getSimpleName());
		}
	}
}
