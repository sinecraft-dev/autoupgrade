package dev.sinecraft.autoupgrade.core;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

public final class VersionResolver {
	private static final Set<String> RESOURCE_PACK_LOADERS = Set.of("minecraft", "fabric", "quilt", "forge", "neoforge");
	private static final Set<String> SHADER_LOADERS = Set.of("iris", "optifine", "canvas");

	private VersionResolver() {
	}

	public static boolean loadersMatch(BundleKind kind, List<String> loaders) {
		return loadersMatch(kind, loaders, AutoUpgradeConstants.LOADER);
	}

	public static boolean loadersMatch(BundleKind kind, List<String> loaders, String loaderName) {
		if (kind == null || loaders == null || loaders.isEmpty()) {
			return false;
		}
		String targetLoader = GameContext.normalizeLoaderName(loaderName);
		for (String loader : loaders) {
			if (loader == null) {
				continue;
			}
			String normalized = loader.toLowerCase(Locale.ROOT);
			boolean match = switch (kind) {
				case MOD -> targetLoader.equals(normalized);
				case RESOURCEPACK -> RESOURCE_PACK_LOADERS.contains(normalized);
				case SHADER -> SHADER_LOADERS.contains(normalized);
				default -> false;
			};
			if (match) {
				return true;
			}
		}
		return false;
	}

	public static boolean isCompatible(ModrinthModels.VersionInfo version, BundleKind kind, GameContext context, AutoUpgradeConfig config) {
		if (version == null || kind == null || !kind.isContent()) {
			return false;
		}
		Optional<ModrinthModels.VersionFile> file = usableFile(version);
		if (file.isEmpty()) {
			return false;
		}
		if (RemoteSources.sourceOf(version) == EntrySource.GITHUB) {
			if (!GitHubCompatibility.matches(kind, version.compatibilityText, file.get().filename, context)) {
				return false;
			}
		} else {
			if (version.gameVersions == null || !version.gameVersions.contains(context.minecraftVersion())) {
				return false;
			}
			if (!loadersMatch(kind, version.loaders, context.loaderName())) {
				return false;
			}
		}
		if (config.updateChannel == null || !config.updateChannel.allows(version.versionType)) {
			return false;
		}
		return true;
	}

	public static Optional<ModrinthModels.VersionFile> usableFile(ModrinthModels.VersionInfo version) {
		if (version == null || version.files == null || version.files.isEmpty()) {
			return Optional.empty();
		}
		List<ModrinthModels.VersionFile> ordered = new ArrayList<>();
		for (ModrinthModels.VersionFile file : version.files) {
			if (file != null && Boolean.TRUE.equals(file.primary)) {
				ordered.add(file);
			}
		}
		for (ModrinthModels.VersionFile file : version.files) {
			if (file != null && !Boolean.TRUE.equals(file.primary)) {
				ordered.add(file);
			}
		}
		for (ModrinthModels.VersionFile file : ordered) {
			if (isUsableFile(file)) {
				return Optional.of(file);
			}
		}
		return Optional.empty();
	}

	private static boolean isUsableFile(ModrinthModels.VersionFile file) {
		if (file == null || file.hashes == null) {
			return false;
		}
		ModrinthModels.FileHashes hashes = file.hashes;
		boolean sha512 = hashes.sha512 != null && !hashes.sha512.isBlank();
		boolean sha256 = hashes.sha256 != null && !hashes.sha256.isBlank();
		boolean sha1 = hashes.sha1 != null && !hashes.sha1.isBlank();
		if (sha512 && !HashUtils.isHex(hashes.sha512, 128)) {
			return false;
		}
		if (sha256 && !HashUtils.isHex(hashes.sha256, 64)) {
			return false;
		}
		if (sha1 && !HashUtils.isHex(hashes.sha1, 40)) {
			return false;
		}
		EntrySource source = RemoteSources.sourceOf(file);
		if (source == EntrySource.MODRINTH) {
			if (!HashUtils.isHex(hashes.sha512, 128)) {
				return false;
			}
		} else if (!sha512 && !sha256 && !sha1) {
			return false;
		}
		if (file.size != null && (file.size < 0 || file.size > AutoUpgradeConstants.MAX_DOWNLOAD_BYTES)) {
			return false;
		}
		try {
			ManifestValidator.requireHttpsUrl(file.url);
			PathSafety.validateFileName(file.filename);
		} catch (AutoUpgradeException e) {
			return false;
		}
		return true;
	}

	public static Optional<ModrinthModels.VersionInfo> selectBest(List<ModrinthModels.VersionInfo> versions, BundleKind kind, GameContext context, AutoUpgradeConfig config) {
		if (versions == null || versions.isEmpty()) {
			return Optional.empty();
		}
		List<ModrinthModels.VersionInfo> candidates = new ArrayList<>();
		for (ModrinthModels.VersionInfo version : versions) {
			if (isCompatible(version, kind, context, config)) {
				candidates.add(version);
			}
		}
		if (candidates.isEmpty()) {
			return Optional.empty();
		}
		ModrinthModels.VersionInfo best = candidates.get(0);
		for (ModrinthModels.VersionInfo candidate : candidates) {
			int dateCompare = compareDates(candidate.datePublished, best.datePublished);
			if (dateCompare > 0) {
				best = candidate;
			} else if (dateCompare == 0 && SemanticVersion.compareLoose(candidate.versionNumber, best.versionNumber) > 0) {
				best = candidate;
			}
		}
		return Optional.of(best);
	}

	private static Instant parseDate(String date) {
		if (date == null || date.isBlank()) {
			return null;
		}
		try {
			return Instant.parse(date);
		} catch (DateTimeParseException e) {
			return null;
		}
	}

	private static int compareDates(String left, String right) {
		Instant a = parseDate(left);
		Instant b = parseDate(right);
		if (a == null && b == null) {
			return 0;
		}
		if (a == null) {
			return -1;
		}
		if (b == null) {
			return 1;
		}
		return a.compareTo(b);
	}

	public static boolean isUpdateAvailable(ModrinthModels.VersionInfo candidate, TrackedEntry installed) {
		if (candidate == null || installed == null) {
			return false;
		}
		if (candidate.id != null && candidate.id.equals(installed.versionId)) {
			return false;
		}
		if (candidate.versionNumber != null && installed.versionNumber != null && candidate.versionNumber.equals(installed.versionNumber)) {
			return false;
		}
		Instant candidateDate = parseDate(candidate.datePublished);
		Instant installedDate = parseDate(installed.datePublished);
		if (candidateDate != null && installedDate != null) {
			if (!candidateDate.equals(installedDate)) {
				return candidateDate.isAfter(installedDate);
			}
		}
		if (candidate.versionNumber != null && installed.versionNumber != null) {
			try {
				int compared = SemanticVersion.parse(candidate.versionNumber).compareTo(SemanticVersion.parse(installed.versionNumber));
				if (compared != 0) {
					return compared > 0;
				}
			} catch (RuntimeException ignored) {
			}
		}
		if (candidateDate != null && installedDate == null) {
			return true;
		}
		return installedDate == null;
	}
}
