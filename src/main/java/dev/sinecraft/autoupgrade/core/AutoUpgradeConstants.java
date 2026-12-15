package dev.sinecraft.autoupgrade.core;

public final class AutoUpgradeConstants {
	public static final String MOD_ID = "autoupgrade";
	public static final String MOD_VERSION = "1.0.0";
	public static final String MC_VERSION = "26.4";
	public static final String LOADER_FABRIC = "fabric";
	public static final String LOADER_NEOFORGE = "neoforge";
	public static final String LOADER_FORGE = "forge";
	public static final String LOADER = LOADER_FABRIC;
	public static final String LOADER_VERSION = "0.20.1";
	public static final String TARGET_JAVA_VERSION = "25";
	public static final int RESOURCE_PACK_FORMAT_MAJOR = 104;
	public static final int RESOURCE_PACK_FORMAT_MINOR = 0;
	public static final int BUNDLE_FORMAT = 1;
	public static final String USER_AGENT = "sinecraft-dev/autoupgrade/" + MOD_VERSION + " (https://github.com/sinecraft-dev/autoupgrade)";
	public static final long MAX_DOWNLOAD_BYTES = 512L * 1024 * 1024;
	public static final long MAX_BLOB_BYTES = 1024L * 1024 * 1024;
	public static final long MAX_RAW_FILE_BYTES = 1024L * 1024 * 1024;
	public static final long MAX_TOTAL_IMPORT_BYTES = 32L * 1024 * 1024 * 1024;
	public static final long MAX_MANIFEST_BYTES = 32L * 1024 * 1024;
	public static final int MAX_ENTRIES = 100_000;

	private AutoUpgradeConstants() {
	}
}
