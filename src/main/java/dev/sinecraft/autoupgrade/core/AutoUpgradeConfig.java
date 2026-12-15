package dev.sinecraft.autoupgrade.core;

public final class AutoUpgradeConfig {
	public boolean autoCheckOnStartup = true;
	public boolean autoDownload = true;
	public UpdateChannel updateChannel = UpdateChannel.RELEASE;
	public boolean includeResourcePacksAndShaders = true;
	public boolean backupOldFiles = true;

	public AutoUpgradeConfig copy() {
		AutoUpgradeConfig copy = new AutoUpgradeConfig();
		copy.autoCheckOnStartup = autoCheckOnStartup;
		copy.autoDownload = autoDownload;
		copy.updateChannel = updateChannel == null ? UpdateChannel.RELEASE : updateChannel;
		copy.includeResourcePacksAndShaders = includeResourcePacksAndShaders;
		copy.backupOldFiles = backupOldFiles;
		return copy;
	}

	public void normalize() {
		if (updateChannel == null) {
			updateChannel = UpdateChannel.RELEASE;
		}
	}
}
