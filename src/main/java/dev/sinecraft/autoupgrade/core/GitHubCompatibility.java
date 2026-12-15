package dev.sinecraft.autoupgrade.core;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

public final class GitHubCompatibility {
	private static final List<String> SHADER_LOADERS = List.of("iris", "optifine", "canvas");

	private GitHubCompatibility() {
	}

	public static boolean matches(BundleKind kind, String text, String filename, GameContext context) {
		if (kind == null || context == null || text == null || text.isBlank() || filename == null || filename.isBlank()) {
			return false;
		}
		String lowerName = filename.toLowerCase(Locale.ROOT);
		if (kind == BundleKind.MOD) {
			if (!lowerName.endsWith(".jar") || lowerName.contains("-sources") || lowerName.contains("-javadoc") || lowerName.contains("-dev.jar")) {
				return false;
			}
			if (!containsLoaderToken(filename, context.loaderName())) {
				return false;
			}
			return containsMcVersion(text, context.minecraftVersion());
		}
		if (kind == BundleKind.RESOURCEPACK || kind == BundleKind.SHADER) {
			if (!lowerName.endsWith(".zip")) {
				return false;
			}
			if (!containsMcVersion(text, context.minecraftVersion())) {
				return false;
			}
			if (kind == BundleKind.SHADER) {
				for (String loader : SHADER_LOADERS) {
					if (containsWordToken(text, loader)) {
						return true;
					}
				}
				return false;
			}
			return true;
		}
		return false;
	}

	public static boolean containsMcVersion(String text, String minecraftVersion) {
		if (text == null || minecraftVersion == null || minecraftVersion.isBlank()) {
			return false;
		}
		String quoted = Pattern.quote(minecraftVersion);
		Pattern explicit = Pattern.compile("(?i)(?:mc|minecraft)[-_+ .]?v?" + quoted + "(?!\\d|\\.\\d)");
		if (explicit.matcher(text).find()) {
			return true;
		}
		Pattern standalone = Pattern.compile("(?<![\\d.])" + quoted + "(?!\\d|\\.\\d)");
		return standalone.matcher(text).find();
	}

	public static boolean containsLoaderToken(String text, String loaderName) {
		if (text == null || loaderName == null) {
			return false;
		}
		String normalized = GameContext.normalizeLoaderName(loaderName);
		if (AutoUpgradeConstants.LOADER_NEOFORGE.equals(normalized)) {
			return containsWordToken(text, "neoforge") || containsWordToken(text, "neo-forge") || containsWordToken(text, "neo_forge");
		}
		if (AutoUpgradeConstants.LOADER_FORGE.equals(normalized)) {
			return containsWordToken(text, "forge");
		}
		return containsWordToken(text, normalized);
	}

	public static boolean containsWordToken(String text, String token) {
		if (text == null || token == null || token.isBlank()) {
			return false;
		}
		Pattern pattern = Pattern.compile("(?i)(^|[^a-z])" + Pattern.quote(token) + "([^a-z]|$)");
		return pattern.matcher(text).find();
	}
}
