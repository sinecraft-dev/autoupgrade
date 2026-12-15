package dev.sinecraft.autoupgrade.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

final class RemoteFileVerifier {
	private RemoteFileVerifier() {
	}

	static void verify(Path staged, ModrinthModels.VersionFile file) throws AutoUpgradeException {
		if (file == null || file.hashes == null) {
			deleteQuietly(staged);
			throw new AutoUpgradeException("remote.reason.invalid_hash", file == null ? "missing file" : file.filename);
		}
		ModrinthModels.FileHashes hashes = file.hashes;
		EntrySource source = RemoteSources.sourceOf(file);
		boolean hasSha512 = hashes.sha512 != null && !hashes.sha512.isBlank();
		boolean hasSha256 = hashes.sha256 != null && !hashes.sha256.isBlank();
		boolean hasSha1 = hashes.sha1 != null && !hashes.sha1.isBlank();
		if ((source == EntrySource.MODRINTH && !HashUtils.isHex(hashes.sha512, 128))
			|| (hasSha512 && !HashUtils.isHex(hashes.sha512, 128))
			|| (hasSha256 && !HashUtils.isHex(hashes.sha256, 64))
			|| (hasSha1 && !HashUtils.isHex(hashes.sha1, 40))
			|| (source != EntrySource.MODRINTH && !hasSha512 && !hasSha256 && !hasSha1)) {
			deleteQuietly(staged);
			throw new AutoUpgradeException("remote.reason.invalid_hash", file.filename);
		}
		HashUtils.Hashes actual;
		try {
			actual = HashUtils.hash(staged);
		} catch (IOException e) {
			throw new AutoUpgradeException("remote.reason.download_failed", file.filename);
		}
		if (file.size != null && file.size > 0 && actual.size() != file.size) {
			deleteQuietly(staged);
			throw new AutoUpgradeException("remote.reason.size_mismatch", file.filename + " (expected " + file.size + ", got " + actual.size() + ")");
		}
		if (hasSha512 && !HashUtils.verifyHex(hashes.sha512, actual.sha512())) {
			deleteQuietly(staged);
			throw new AutoUpgradeException("remote.reason.hash_mismatch", file.filename + " SHA-512");
		}
		if (hasSha256 && !HashUtils.verifyHex(hashes.sha256, actual.sha256())) {
			deleteQuietly(staged);
			throw new AutoUpgradeException("remote.reason.hash_mismatch", file.filename + " SHA-256");
		}
		if (hasSha1 && !HashUtils.verifyHex(hashes.sha1, actual.sha1())) {
			deleteQuietly(staged);
			throw new AutoUpgradeException("remote.reason.hash_mismatch", file.filename + " SHA-1");
		}
	}

	private static void deleteQuietly(Path path) {
		try {
			Files.deleteIfExists(path);
		} catch (IOException ignored) {
		}
	}
}
