package dev.sinecraft.autoupgrade.core;

import java.util.LinkedHashMap;
import java.util.Map;

public final class AutoUpgradeConfig {
	public boolean autoCheckOnStartup = true;
	public boolean autoDownload = true;
	public UpdateChannel updateChannel = UpdateChannel.RELEASE;
	public boolean includeResourcePacksAndShaders = true;
	public boolean backupOldFiles = true;
	public boolean autoInstallRequiredDependencies = true;
	public boolean enableGitHubSource = true;
	public boolean enableCurseForgeSource = true;
	public Map<String, String> githubRepositories = new LinkedHashMap<>();
	public String serverSyncUrl = "";
	public boolean serverSyncAutoCheckOnStartup = true;
	public boolean serverSyncAutoInstall = false;

	public AutoUpgradeConfig copy() {
		AutoUpgradeConfig copy = new AutoUpgradeConfig();
		copy.autoCheckOnStartup = autoCheckOnStartup;
		copy.autoDownload = autoDownload;
		copy.updateChannel = updateChannel == null ? UpdateChannel.RELEASE : updateChannel;
		copy.includeResourcePacksAndShaders = includeResourcePacksAndShaders;
		copy.backupOldFiles = backupOldFiles;
		copy.autoInstallRequiredDependencies = autoInstallRequiredDependencies;
		copy.enableGitHubSource = enableGitHubSource;
		copy.enableCurseForgeSource = enableCurseForgeSource;
		copy.githubRepositories = githubRepositories == null ? new LinkedHashMap<>() : new LinkedHashMap<>(githubRepositories);
		copy.serverSyncUrl = serverSyncUrl == null ? "" : serverSyncUrl;
		copy.serverSyncAutoCheckOnStartup = serverSyncAutoCheckOnStartup;
		copy.serverSyncAutoInstall = serverSyncAutoInstall;
		return copy;
	}

	public void normalize() {
		if (updateChannel == null) {
			updateChannel = UpdateChannel.RELEASE;
		}
		if (githubRepositories == null) {
			githubRepositories = new LinkedHashMap<>();
		}
		if (serverSyncUrl == null) {
			serverSyncUrl = "";
		}
	}
}
