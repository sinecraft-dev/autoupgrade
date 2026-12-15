package dev.sinecraft.autoupgrade.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class FakeModrinthApi implements ModrinthApi {
	public final Map<String, List<ModrinthModels.VersionInfo>> versionsByProject = new LinkedHashMap<>();
	public final Map<String, ModrinthModels.VersionInfo> versionsById = new LinkedHashMap<>();
	public final Map<String, ModrinthModels.ProjectInfo> projects = new LinkedHashMap<>();
	public final Map<String, ModrinthModels.VersionInfo> matchesBySha1 = new LinkedHashMap<>();
	public final Map<String, byte[]> downloads = new LinkedHashMap<>();
	public final Map<String, byte[]> downloadsBySha1 = new LinkedHashMap<>();
	public final java.util.Set<String> failingProjects = new java.util.HashSet<>();
	public final java.util.Set<String> failingVersions = new java.util.HashSet<>();
	public final java.util.Set<String> failingDownloads = new java.util.HashSet<>();
	public int lookupCalls;
	public int downloadCalls;
	public boolean failLookup;

	public ModrinthModels.ProjectInfo addProject(String id, String type, String title) {
		ModrinthModels.ProjectInfo project = new ModrinthModels.ProjectInfo();
		project.id = id;
		project.slug = id.toLowerCase();
		project.title = title;
		project.projectType = type;
		projects.put(id, project);
		return project;
	}

	public ModrinthModels.VersionInfo addVersion(
		String projectId,
		String versionId,
		String versionNumber,
		String versionType,
		String datePublished,
		List<String> loaders,
		List<String> gameVersions,
		String filename,
		byte[] bytes
	) {
		ModrinthModels.VersionInfo version = new ModrinthModels.VersionInfo();
		version.id = versionId;
		version.projectId = projectId;
		version.versionNumber = versionNumber;
		version.name = projectId + " " + versionNumber;
		version.versionType = versionType;
		version.datePublished = datePublished;
		version.loaders = new ArrayList<>(loaders);
		version.gameVersions = new ArrayList<>(gameVersions);
		ModrinthModels.VersionFile file = new ModrinthModels.VersionFile();
		file.filename = filename;
		file.url = "https://cdn.modrinth.com/data/" + projectId + "/versions/" + versionId + "/" + filename;
		file.size = (long) bytes.length;
		file.primary = true;
		HashUtils.Hashes hashes = new HashUtils.Hashes(sha1(bytes), HashUtils.sha512(bytes), sha256(bytes), bytes.length);
		file.hashes = new ModrinthModels.FileHashes();
		file.hashes.sha1 = hashes.sha1();
		file.hashes.sha512 = hashes.sha512();
		file.hashes.sha256 = hashes.sha256();
		version.files = new ArrayList<>(List.of(file));
		versionsById.put(versionId, version);
		versionsByProject.computeIfAbsent(projectId, key -> new ArrayList<>()).add(version);
		downloads.put(file.url, bytes);
		downloadsBySha1.put(hashes.sha1(), bytes);
		matchesBySha1.put(hashes.sha1(), version);
		return version;
	}

	public void addDependency(ModrinthModels.VersionInfo version, String projectId, String versionId, String type) {
		ModrinthModels.Dependency dependency = new ModrinthModels.Dependency();
		dependency.projectId = projectId;
		dependency.versionId = versionId;
		dependency.dependencyType = type;
		version.dependencies.add(dependency);
	}

	public void failProject(String id) {
		failingProjects.add(id);
	}

	public void failDownload(String urlOrSha) {
		failingDownloads.add(urlOrSha);
	}

	@Override
	public LookupResult lookupVersionsBySha1(List<String> sha1Hashes) throws AutoUpgradeException {
		lookupCalls++;
		if (failLookup) {
			throw new AutoUpgradeException("remote.reason.network_error", "simulated lookup failure", true);
		}
		Map<String, ModrinthModels.VersionInfo> result = new LinkedHashMap<>();
		for (String sha1 : sha1Hashes) {
			ModrinthModels.VersionInfo version = matchesBySha1.get(sha1);
			if (version != null) {
				result.put(sha1, version);
			}
		}
		return new LookupResult(result, 0, 1);
	}

	@Override
	public List<ModrinthModels.VersionInfo> getProjectVersions(String projectId) throws AutoUpgradeException {
		if (failingProjects.contains(projectId)) {
			throw new AutoUpgradeException("remote.reason.network_error", "simulated network failure", true);
		}
		return versionsByProject.getOrDefault(projectId, List.of());
	}

	@Override
	public ModrinthModels.VersionInfo getVersion(String versionId) throws AutoUpgradeException {
		if (failingVersions.contains(versionId)) {
			throw new AutoUpgradeException("remote.reason.network_error", "simulated network failure", true);
		}
		return versionsById.get(versionId);
	}

	@Override
	public ModrinthModels.ProjectInfo getProjectBySlug(String slug) {
		if (slug == null) {
			return null;
		}
		for (ModrinthModels.ProjectInfo project : projects.values()) {
			if (slug.equalsIgnoreCase(project.slug) || slug.equalsIgnoreCase(project.id)) {
				return project;
			}
		}
		return null;
	}

	@Override
	public Map<String, ModrinthModels.ProjectInfo> getProjects(Collection<String> projectIds) {
		Map<String, ModrinthModels.ProjectInfo> result = new LinkedHashMap<>();
		for (String id : projectIds) {
			if (projects.containsKey(id)) {
				result.put(id, projects.get(id));
			}
		}
		return result;
	}

	@Override
	public void downloadFile(ModrinthModels.VersionFile file, Path destination) throws AutoUpgradeException {
		downloadCalls++;
		if (failingDownloads.contains(file.url) || failingDownloads.contains(file.hashes.sha512) || failingDownloads.contains(file.filename)) {
			throw new AutoUpgradeException("remote.reason.network_error", "simulated download failure", true);
		}
		byte[] bytes = downloads.get(file.url);
		if (bytes == null) {
			bytes = downloadsBySha1.get(file.hashes.sha1);
		}
		if (bytes == null) {
			throw new AutoUpgradeException("remote.reason.download_failed", "not found: " + file.filename);
		}
		try {
			Files.createDirectories(destination.getParent());
			Files.write(destination, bytes);
		} catch (IOException e) {
			throw new AutoUpgradeException("bundle.error.write_failed", e.getClass().getSimpleName());
		}
	}

	private static String sha1(byte[] bytes) {
		try {
			java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-1");
			return java.util.HexFormat.of().formatHex(digest.digest(bytes));
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	private static String sha256(byte[] bytes) {
		try {
			java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
			return java.util.HexFormat.of().formatHex(digest.digest(bytes));
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}
}
