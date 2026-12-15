package dev.sinecraft.autoupgrade.core;

import java.util.Locale;
import java.util.Optional;

public enum EntrySource {
	MODRINTH("modrinth"),
	GITHUB("github"),
	CURSEFORGE("curseforge"),
	LOCAL("local"),
	RAW("raw");

	private final String jsonName;

	EntrySource(String jsonName) {
		this.jsonName = jsonName;
	}

	public String jsonName() {
		return jsonName;
	}

	public boolean isRemote() {
		return this == MODRINTH || this == GITHUB || this == CURSEFORGE;
	}

	public static Optional<EntrySource> fromJson(String value) {
		if (value == null) {
			return Optional.empty();
		}
		String normalized = value.toLowerCase(Locale.ROOT);
		for (EntrySource source : values()) {
			if (source.jsonName.equals(normalized)) {
				return Optional.of(source);
			}
		}
		return Optional.empty();
	}
}
