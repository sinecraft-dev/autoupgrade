package dev.sinecraft.autoupgrade.core;

import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;

public interface ModrinthApi {
	LookupResult lookupVersionsBySha1(List<String> sha1Hashes) throws AutoUpgradeException;

	List<ModrinthModels.VersionInfo> getProjectVersions(String projectId) throws AutoUpgradeException;

	ModrinthModels.VersionInfo getVersion(String versionId) throws AutoUpgradeException;

	Map<String, ModrinthModels.ProjectInfo> getProjects(Collection<String> projectIds) throws AutoUpgradeException;

	default ModrinthModels.ProjectInfo getProjectBySlug(String slug) throws AutoUpgradeException {
		return null;
	}

	void downloadFile(ModrinthModels.VersionFile file, Path destination) throws AutoUpgradeException;

	record LookupResult(Map<String, ModrinthModels.VersionInfo> matches, int failedBatches, int totalBatches) {
		public LookupResult {
			matches = Map.copyOf(matches);
		}

		public static LookupResult empty() {
			return new LookupResult(Map.of(), 0, 0);
		}
	}
}
