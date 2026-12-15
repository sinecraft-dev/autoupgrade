package dev.sinecraft.autoupgrade.core;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

public interface GitHubApi {
	List<ModrinthModels.VersionInfo> getProjectVersions(String repo) throws AutoUpgradeException;

	Optional<ModrinthModels.VersionInfo> findAssetByHash(String repo, BundleKind kind, HashUtils.Hashes localHashes, GameContext sourceContext) throws AutoUpgradeException;

	void downloadFile(ModrinthModels.VersionFile file, Path destination) throws AutoUpgradeException;
}
