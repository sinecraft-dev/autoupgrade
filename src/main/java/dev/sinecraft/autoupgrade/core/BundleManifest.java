package dev.sinecraft.autoupgrade.core;

import java.util.ArrayList;
import java.util.List;

public final class BundleManifest {
	public int format = AutoUpgradeConstants.BUNDLE_FORMAT;
	public String bundleId;
	public String createdAt;
	public SourceInfo source;
	public List<ManifestEntry> entries = new ArrayList<>();

	public static final class SourceInfo {
		public String minecraft;
		public String loader;
		public String loaderVersion;
		public String java;
		public String modVersion;
	}

	public static final class ModrinthRef {
		public String projectId;
		public String versionId;
		public String versionNumber;
		public String modVersion;
		public String name;
		public String downloadUrl;
		public String filename;
		public String versionType;
		public String datePublished;
		public String sha1;
		public String sha512;
		public List<String> gameVersions = new ArrayList<>();
		public List<String> loaders = new ArrayList<>();
		public Long size;
	}
}
