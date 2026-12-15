package dev.sinecraft.autoupgrade.core;

import java.util.ArrayList;
import java.util.List;

public final class ModrinthModels {
	private ModrinthModels() {
	}

	public static final class ProjectInfo {
		public String id;
		public String slug;
		public String title;
		public String projectType;
		public String sourceUrl;
		public String issuesUrl;
		public List<String> loaders = new ArrayList<>();
		public List<String> gameVersions = new ArrayList<>();
	}

	public static final class VersionInfo {
		public String id;
		public String projectId;
		public String source;
		public String repo;
		public String compatibilityText;
		public String kindHint;
		public String versionNumber;
		public String name;
		public String versionType;
		public String datePublished;
		public List<String> gameVersions = new ArrayList<>();
		public List<String> loaders = new ArrayList<>();
		public List<Dependency> dependencies = new ArrayList<>();
		public List<VersionFile> files = new ArrayList<>();
	}

	public static final class VersionFile {
		public String filename;
		public String url;
		public String source;
		public FileHashes hashes;
		public Long size;
		public Boolean primary;
		public String fileType;
	}

	public static final class FileHashes {
		public String sha1;
		public String sha512;
		public String sha256;
	}

	public static final class Dependency {
		public String versionId;
		public String projectId;
		public String fileName;
		public String dependencyType;
	}
}
