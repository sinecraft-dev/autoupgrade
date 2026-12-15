package dev.sinecraft.autoupgrade.core;

import java.io.InputStream;
import java.util.Properties;

public final class PlatformInfo {
	private static final String RESOURCE = "/autoupgrade-platform.properties";
	private static final Properties VALUES = load();

	private PlatformInfo() {
	}

	private static Properties load() {
		Properties properties = new Properties();
		try (InputStream stream = PlatformInfo.class.getResourceAsStream(RESOURCE)) {
			if (stream != null) {
				properties.load(stream);
			}
		} catch (Exception ignored) {
		}
		return properties;
	}

	public static String minecraftVersion() {
		return text("minecraft.version", AutoUpgradeConstants.MC_VERSION);
	}

	public static String javaVersion() {
		return text("java.version", AutoUpgradeConstants.TARGET_JAVA_VERSION);
	}

	public static String modVersion() {
		return text("mod.version", AutoUpgradeConstants.MOD_VERSION);
	}

	public static int resourcePackFormatMajor() {
		return number("resourcePackFormat.major", AutoUpgradeConstants.RESOURCE_PACK_FORMAT_MAJOR);
	}

	public static int resourcePackFormatMinor() {
		return number("resourcePackFormat.minor", AutoUpgradeConstants.RESOURCE_PACK_FORMAT_MINOR);
	}

	private static String text(String key, String fallback) {
		String value = VALUES.getProperty(key);
		return value == null || value.isBlank() ? fallback : value.trim();
	}

	private static int number(String key, int fallback) {
		String value = VALUES.getProperty(key);
		if (value == null || value.isBlank()) {
			return fallback;
		}
		try {
			return Integer.parseInt(value.trim());
		} catch (NumberFormatException e) {
			return fallback;
		}
	}
}
