package dev.sinecraft.autoupgrade.core;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface CurseForgeApi {
	boolean isConfigured();

	Map<Long, ModrinthModels.VersionInfo> lookupByFingerprints(List<Long> fingerprints) throws AutoUpgradeException;

	List<ModrinthModels.VersionInfo> getProjectVersions(String modId) throws AutoUpgradeException;

	default Optional<String> findModIdBySlug(String slug) throws AutoUpgradeException {
		return Optional.empty();
	}

	void downloadFile(ModrinthModels.VersionFile file, Path destination) throws AutoUpgradeException;
}
