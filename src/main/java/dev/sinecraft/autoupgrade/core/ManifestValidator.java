package dev.sinecraft.autoupgrade.core;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

public final class ManifestValidator {
	private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9_-]{1,128}");
	private static final Pattern CONTROL = Pattern.compile("[\\x00-\\x1f\\x7f]");

	private ManifestValidator() {
	}

	public static void validate(BundleManifest manifest) throws AutoUpgradeException {
		if (manifest == null) {
			throw invalid("manifest is null");
		}
		if (manifest.format != AutoUpgradeConstants.BUNDLE_FORMAT) {
			throw new AutoUpgradeException("bundle.error.unsupported_format", String.valueOf(manifest.format));
		}
		if (manifest.entries == null) {
			throw invalid("entries is missing");
		}
		if (manifest.entries.size() > AutoUpgradeConstants.MAX_ENTRIES) {
			throw invalid("too many entries: " + manifest.entries.size());
		}
		Set<String> destinations = new HashSet<>();
		List<ManifestEntry> entries = manifest.entries;
		for (int i = 0; i < entries.size(); i++) {
			ManifestEntry entry = entries.get(i);
			if (entry == null) {
				throw invalid("entry " + i + " is null");
			}
			validateEntry(entry, i);
			String destination = destinationKey(entry);
			if (!destinations.add(destination)) {
				throw invalid("duplicate destination path: " + destination);
			}
		}
	}

	private static void validateEntry(ManifestEntry entry, int index) throws AutoUpgradeException {
		BundleKind kind = BundleKind.fromManifestName(entry.kind)
			.orElseThrow(() -> invalid("entry " + index + " has unknown kind: " + entry.kind));
		EntrySource source = EntrySource.fromJson(entry.source)
			.orElseThrow(() -> invalid("entry " + index + " has unknown source: " + entry.source));
		validateName(entry.name, index);
		PathSafety.validateRelativePath(entry.path);
		if (entry.size != null && entry.size < 0) {
			throw invalid("entry " + index + " has a negative size");
		}
		switch (source) {
			case MODRINTH -> validateRemote(entry, kind, index);
			case GITHUB, CURSEFORGE -> validateSourceRemote(entry, kind, source, index);
			case LOCAL -> validateLocal(entry, kind, index);
			case RAW -> validateRaw(entry, kind, index);
		}
	}

	private static void validateSourceRemote(ManifestEntry entry, BundleKind kind, EntrySource source, int index) throws AutoUpgradeException {
		if (!kind.isContent()) {
			throw invalid("entry " + index + " uses " + source.jsonName() + " source for non-content kind");
		}
		if (!PathSafety.isRestorableContentPath(kind, entry.path)) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", entry.path);
		}
		if (!HashUtils.isHex(entry.sha512, 128)) {
			throw invalid("entry " + index + " is missing a valid sha512");
		}
		requireOptionalHex(entry.sha1, 40, "sha1", index);
		requireOptionalHex(entry.sha256, 64, "sha256", index);
		BundleManifest.SourceRef ref = entry.sourceRef;
		if (ref == null) {
			throw invalid("entry " + index + " is missing source metadata");
		}
		requireSafeId(ref.versionId, "versionId", index);
		PathSafety.validateFileName(ref.filename);
		if (kind == BundleKind.MOD && !ref.filename.toLowerCase(Locale.ROOT).endsWith(".jar")) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", ref.filename);
		}
		requireHttpsUrl(ref.downloadUrl);
		requireSourceHash(ref, index);
		if (source == EntrySource.GITHUB) {
			if (ref.repo == null || !ref.repo.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,99}/[A-Za-z0-9_.-]{1,100}") || ref.repo.contains("..")) {
				throw invalid("entry " + index + " has an invalid GitHub repository");
			}
			if (ref.releaseId != null && !ref.releaseId.isBlank() && !ref.releaseId.matches("[0-9]{1,20}")) {
				throw invalid("entry " + index + " has an invalid GitHub release id");
			}
			if (ref.assetId != null && !ref.assetId.isBlank() && !ref.assetId.matches("[0-9]{1,20}")) {
				throw invalid("entry " + index + " has an invalid GitHub asset id");
			}
		} else {
			if (ref.modId == null || !ref.modId.matches("[0-9]{1,20}")) {
				throw invalid("entry " + index + " has an invalid CurseForge mod id");
			}
			if (ref.fileId != null && !ref.fileId.isBlank() && !ref.fileId.matches("[0-9]{1,20}")) {
				throw invalid("entry " + index + " has an invalid CurseForge file id");
			}
		}
		destinationKey(entry);
	}

	private static void requireSourceHash(BundleManifest.SourceRef ref, int index) throws AutoUpgradeException {
		boolean validSha512 = ref.sha512 != null && HashUtils.isHex(ref.sha512, 128);
		boolean validSha256 = ref.sha256 != null && HashUtils.isHex(ref.sha256, 64);
		boolean validSha1 = ref.sha1 != null && HashUtils.isHex(ref.sha1, 40);
		if (ref.sha512 != null && !ref.sha512.isBlank() && !validSha512) {
			throw invalid("entry " + index + " has an invalid source sha512");
		}
		if (ref.sha256 != null && !ref.sha256.isBlank() && !validSha256) {
			throw invalid("entry " + index + " has an invalid source sha256");
		}
		if (ref.sha1 != null && !ref.sha1.isBlank() && !validSha1) {
			throw invalid("entry " + index + " has an invalid source sha1");
		}
		if (!validSha512 && !validSha256 && !validSha1) {
			throw invalid("entry " + index + " has no verifiable source hash");
		}
	}

	private static void validateRemote(ManifestEntry entry, BundleKind kind, int index) throws AutoUpgradeException {
		if (!kind.isContent()) {
			throw invalid("entry " + index + " uses Modrinth source for non-content kind");
		}
		if (!PathSafety.isRestorableContentPath(kind, entry.path)) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", entry.path);
		}
		if (!HashUtils.isHex(entry.sha512, 128)) {
			throw invalid("entry " + index + " is missing a valid sha512");
		}
		requireOptionalHex(entry.sha1, 40, "sha1", index);
		BundleManifest.ModrinthRef ref = entry.modrinth;
		if (ref == null) {
			throw invalid("entry " + index + " is missing Modrinth metadata");
		}
		requireSafeId(ref.projectId, "projectId", index);
		requireSafeId(ref.versionId, "versionId", index);
		PathSafety.validateFileName(ref.filename);
		if (kind == BundleKind.MOD && !ref.filename.toLowerCase(Locale.ROOT).endsWith(".jar")) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", ref.filename);
		}
		requireHttpsUrl(ref.downloadUrl);
		if (!HashUtils.isHex(ref.sha512, 128)) {
			throw invalid("entry " + index + " has an invalid Modrinth sha512");
		}
		if (ref.sha1 != null) {
			requireOptionalHex(ref.sha1, 40, "Modrinth sha1", index);
		}
		destinationKey(entry);
	}

	private static void validateLocal(ManifestEntry entry, BundleKind kind, int index) throws AutoUpgradeException {
		if (!kind.isContent()) {
			throw invalid("entry " + index + " uses local source for non-content kind");
		}
		if (!PathSafety.isRestorableContentPath(kind, entry.path)) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", entry.path);
		}
		if (kind == BundleKind.MOD && !entry.path.toLowerCase(Locale.ROOT).endsWith(".jar")) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", entry.path);
		}
		PathSafety.validateBlobPath(entry.blob);
		if (!HashUtils.isHex(entry.sha512, 128)) {
			throw invalid("entry " + index + " is missing a valid sha512");
		}
		requireOptionalHex(entry.sha1, 40, "sha1", index);
		requireOptionalHex(entry.sha256, 64, "sha256", index);
	}

	private static void validateRaw(ManifestEntry entry, BundleKind kind, int index) throws AutoUpgradeException {
		if (kind == BundleKind.MOD) {
			throw invalid("entry " + index + " cannot restore mods as raw files");
		}
		if (entry.blob != null && !entry.blob.isBlank()) {
			throw invalid("entry " + index + " raw file must not reference a blob");
		}
		if (!PathSafety.isRestorableRawPath(entry.path)) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", entry.path);
		}
		if (!rawKindMatchesPath(kind, entry.path)) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", entry.path);
		}
		if (entry.sha512 != null) {
			requireOptionalHex(entry.sha512, 128, "sha512", index);
		}
		requireOptionalHex(entry.sha1, 40, "sha1", index);
		requireOptionalHex(entry.sha256, 64, "sha256", index);
	}

	private static boolean rawKindMatchesPath(BundleKind kind, String path) {
		return switch (kind) {
			case CONFIG -> path.startsWith("config/");
			case SAVE -> path.startsWith("saves/");
			case RESOURCEPACK -> path.startsWith("resourcepacks/");
			case SHADER -> path.startsWith("shaderpacks/");
			case OPTIONS -> "options.txt".equals(path);
			case FILE -> "servers.dat".equals(path);
			default -> false;
		};
	}

	private static void validateName(String name, int index) throws AutoUpgradeException {
		if (name == null || name.isBlank() || name.length() > 512 || CONTROL.matcher(name).find()) {
			throw invalid("entry " + index + " has an invalid name");
		}
	}

	private static void requireSafeId(String value, String field, int index) throws AutoUpgradeException {
		if (value == null || !SAFE_ID.matcher(value).matches()) {
			throw invalid("entry " + index + " has an invalid " + field);
		}
	}

	private static void requireOptionalHex(String value, int length, String label, int index) throws AutoUpgradeException {
		if (value != null && !HashUtils.isHex(value, length)) {
			throw invalid("entry " + index + " has an invalid " + label);
		}
	}

	public static void requireHttpsUrl(String url) throws AutoUpgradeException {
		if (url == null || url.isBlank() || url.length() > 2048 || CONTROL.matcher(url).find()) {
			throw new AutoUpgradeException("bundle.error.unsafe_url", String.valueOf(url));
		}
		try {
			URI uri = new URI(url);
			String scheme = uri.getScheme();
			String host = uri.getHost();
			if (scheme == null || !"https".equals(scheme.toLowerCase(Locale.ROOT))) {
				throw new AutoUpgradeException("bundle.error.unsafe_url", url);
			}
			if (host == null || host.isBlank() || uri.getUserInfo() != null) {
				throw new AutoUpgradeException("bundle.error.unsafe_url", url);
			}
			if (uri.getPort() != -1 && uri.getPort() != 443) {
				throw new AutoUpgradeException("bundle.error.unsafe_url", url);
			}
		} catch (URISyntaxException e) {
			throw new AutoUpgradeException("bundle.error.unsafe_url", url);
		}
	}

	public static String destinationKey(ManifestEntry entry) throws AutoUpgradeException {
		EntrySource source = EntrySource.fromJson(entry.source)
			.orElseThrow(() -> invalid("unknown source: " + entry.source));
		if (source == EntrySource.MODRINTH) {
			BundleKind kind = BundleKind.fromManifestName(entry.kind)
				.orElseThrow(() -> invalid("unknown kind: " + entry.kind));
			return kind.directory() + "/" + PathSafety.validateFileName(entry.modrinth.filename);
		}
		if (source == EntrySource.GITHUB || source == EntrySource.CURSEFORGE) {
			if (entry.sourceRef == null) {
				throw invalid("missing source metadata");
			}
			BundleKind kind = BundleKind.fromManifestName(entry.kind)
				.orElseThrow(() -> invalid("unknown kind: " + entry.kind));
			return kind.directory() + "/" + PathSafety.validateFileName(entry.sourceRef.filename);
		}
		return entry.path;
	}

	public static ManifestEntry findEntry(BundleManifest manifest, int kind, String path) {
		for (ManifestEntry entry : manifest.entries) {
			Optional<BundleKind> entryKind = BundleKind.fromManifestName(entry.kind);
			if (entryKind.isPresent() && entryKind.get().ordinal() == kind && path.equals(entry.path)) {
				return entry;
			}
		}
		return null;
	}

	private static AutoUpgradeException invalid(String detail) {
		return new AutoUpgradeException("bundle.error.manifest_invalid", detail);
	}
}
