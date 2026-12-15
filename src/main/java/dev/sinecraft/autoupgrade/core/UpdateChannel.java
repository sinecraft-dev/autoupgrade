package dev.sinecraft.autoupgrade.core;

import java.util.Locale;

public enum UpdateChannel {
	RELEASE,
	BETA;

	public boolean allows(String versionType) {
		if (versionType == null) {
			return false;
		}
		String normalized = versionType.toLowerCase(Locale.ROOT);
		if ("release".equals(normalized)) {
			return true;
		}
		return this == BETA && "beta".equals(normalized);
	}

	public String translationKey() {
		return "autoupgrade.channel." + name().toLowerCase(Locale.ROOT);
	}
}
