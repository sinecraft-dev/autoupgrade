package dev.sinecraft.autoupgrade.core;

import java.util.Locale;
import java.util.Optional;

public enum BundleKind {
	MOD("mod", "mods"),
	RESOURCEPACK("resourcepack", "resourcepacks"),
	SHADER("shader", "shaderpacks"),
	CONFIG("config", null),
	SAVE("save", null),
	OPTIONS("options", null),
	FILE("file", null);

	private final String manifestName;
	private final String directory;

	BundleKind(String manifestName, String directory) {
		this.manifestName = manifestName;
		this.directory = directory;
	}

	public String manifestName() {
		return manifestName;
	}

	public String directory() {
		return directory;
	}

	public boolean isContent() {
		return this == MOD || this == RESOURCEPACK || this == SHADER;
	}

	public static Optional<BundleKind> fromManifestName(String value) {
		if (value == null) {
			return Optional.empty();
		}
		String normalized = value.toLowerCase(Locale.ROOT);
		for (BundleKind kind : values()) {
			if (kind.manifestName.equals(normalized)) {
				return Optional.of(kind);
			}
		}
		return Optional.empty();
	}

	public static BundleKind fromModrinthType(String projectType) {
		if (projectType == null) {
			return null;
		}
		return switch (projectType.toLowerCase(Locale.ROOT)) {
			case "mod" -> MOD;
			case "resourcepack", "resource_pack" -> RESOURCEPACK;
			case "shader", "shaderpack", "shader_pack" -> SHADER;
			default -> null;
		};
	}
}
