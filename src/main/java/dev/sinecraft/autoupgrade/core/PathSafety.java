package dev.sinecraft.autoupgrade.core;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

public final class PathSafety {
	private static final Set<String> WINDOWS_RESERVED = Set.of(
		"CON", "PRN", "AUX", "NUL",
		"COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
		"LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
	);
	private static final Set<String> RESTORABLE_ROOTS = Set.of(
		"saves", "config", "resourcepacks", "shaderpacks", "mods"
	);
	private static final Set<String> RAW_ROOTS = Set.of(
		"saves", "config", "resourcepacks", "shaderpacks"
	);

	private PathSafety() {
	}

	public static String validateRelativePath(String rawPath) throws AutoUpgradeException {
		if (rawPath == null || rawPath.isBlank()) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", "empty path");
		}
		if (rawPath.length() > 1024) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", "path too long");
		}
		if (rawPath.startsWith("/") || rawPath.startsWith("\\") || rawPath.startsWith("~")) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", rawPath);
		}
		if (rawPath.indexOf('\\') >= 0 || rawPath.indexOf(':') >= 0 || rawPath.indexOf('\0') >= 0) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", rawPath);
		}
		String[] segments = rawPath.split("/", -1);
		for (String segment : segments) {
			validateSegment(segment, rawPath);
		}
		return rawPath;
	}

	public static String validateFileName(String name) throws AutoUpgradeException {
		if (name == null || name.isBlank() || name.contains("/") || name.contains("\\")) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", String.valueOf(name));
		}
		validateSegment(name, name);
		return name;
	}

	private static void validateSegment(String segment, String fullPath) throws AutoUpgradeException {
		if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment) || segment.length() > 255) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", fullPath);
		}
		if (segment.endsWith(".") || segment.endsWith(" ")) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", fullPath);
		}
		for (int i = 0; i < segment.length(); i++) {
			char c = segment.charAt(i);
			if (c < 0x20 || c == 0x7f || "<>:\"|?*".indexOf(c) >= 0) {
				throw new AutoUpgradeException("bundle.error.unsafe_path", fullPath);
			}
		}
		String base = segment;
		int dot = base.indexOf('.');
		if (dot >= 0) {
			base = base.substring(0, dot);
		}
		if (WINDOWS_RESERVED.contains(base.toUpperCase(Locale.ROOT))) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", fullPath);
		}
	}

	public static Path resolveUnder(Path baseDir, String relativePath) throws AutoUpgradeException {
		String relative = validateRelativePath(relativePath);
		Path base = baseDir.toAbsolutePath().normalize();
		Path target;
		try {
			target = base.resolve(relative).normalize();
		} catch (InvalidPathException e) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", relativePath);
		}
		if (!target.startsWith(base) || target.equals(base)) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", relativePath);
		}
		rejectSymlinkComponents(base, target);
		return target;
	}

	private static void rejectSymlinkComponents(Path base, Path target) throws AutoUpgradeException {
		Path current = base;
		Path relative = base.relativize(target);
		for (Path part : relative) {
			current = current.resolve(part);
			if (Files.exists(current) && Files.isSymbolicLink(current)) {
				throw new AutoUpgradeException("bundle.error.unsafe_path", base.relativize(target).toString().replace('\\', '/'));
			}
		}
	}

	public static String validateBlobPath(String blobPath) throws AutoUpgradeException {
		if (blobPath == null || !blobPath.startsWith("blobs/")) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", String.valueOf(blobPath));
		}
		String name = blobPath.substring("blobs/".length());
		if (name.contains("/")) {
			throw new AutoUpgradeException("bundle.error.unsafe_path", blobPath);
		}
		validateFileName(name);
		return blobPath;
	}

	public static boolean isRestorableRawPath(String relativePath) {
		String first = firstSegment(relativePath);
		return RAW_ROOTS.contains(first) || "options.txt".equals(relativePath) || "servers.dat".equals(relativePath);
	}

	public static boolean isRestorableContentPath(BundleKind kind, String relativePath) {
		String first = firstSegment(relativePath);
		return RESTORABLE_ROOTS.contains(first) && kind.directory() != null && kind.directory().equals(first);
	}

	public static boolean isDisableableModPath(String relativePath) {
		return firstSegment(relativePath).equals("mods") && relativePath.endsWith(".jar");
	}

	public static String disabledModPath(String relativePath) {
		return relativePath.endsWith(".disabled") ? relativePath : relativePath + ".disabled";
	}

	public static String basename(String relativePath) {
		int slash = relativePath.lastIndexOf('/');
		return slash >= 0 ? relativePath.substring(slash + 1) : relativePath;
	}

	public static String parentDirectory(String relativePath) {
		int slash = relativePath.lastIndexOf('/');
		return slash >= 0 ? relativePath.substring(0, slash) : "";
	}

	public static String firstSegment(String relativePath) {
		int slash = relativePath.indexOf('/');
		return slash >= 0 ? relativePath.substring(0, slash) : relativePath;
	}
}
