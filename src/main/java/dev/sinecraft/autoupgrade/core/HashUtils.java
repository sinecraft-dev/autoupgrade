package dev.sinecraft.autoupgrade.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

public final class HashUtils {
	private HashUtils() {
	}

	public record Hashes(String sha1, String sha512, String sha256, long size) {
	}

	public static Hashes hash(Path file) throws IOException {
		MessageDigest sha1 = digest("SHA-1");
		MessageDigest sha512 = digest("SHA-512");
		MessageDigest sha256 = digest("SHA-256");
		long total = 0;
		byte[] buffer = new byte[65536];
		try (InputStream in = Files.newInputStream(file)) {
			int read;
			while ((read = in.read(buffer)) != -1) {
				sha1.update(buffer, 0, read);
				sha512.update(buffer, 0, read);
				sha256.update(buffer, 0, read);
				total += read;
			}
		}
		return new Hashes(hex(sha1.digest()), hex(sha512.digest()), hex(sha256.digest()), total);
	}

	public static String sha1(Path file) throws IOException {
		return hash(file).sha1();
	}

	public static String sha512(Path file) throws IOException {
		return hash(file).sha512();
	}

	public static String sha256(Path file) throws IOException {
		return hash(file).sha256();
	}

	public static String sha1(byte[] bytes) {
		return hex(digest("SHA-1").digest(bytes));
	}

	public static String sha512(byte[] bytes) {
		return hex(digest("SHA-512").digest(bytes));
	}

	public static String hex(byte[] bytes) {
		return HexFormat.of().formatHex(bytes);
	}

	public static boolean isHex(String value, int exactLength) {
		if (value == null || value.length() != exactLength) {
			return false;
		}
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			boolean digit = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
			if (!digit) {
				return false;
			}
		}
		return true;
	}

	public static boolean verifyHex(String expected, String actual) {
		if (expected == null || actual == null) {
			return false;
		}
		byte[] left = expected.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
		byte[] right = actual.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
		return MessageDigest.isEqual(left, right);
	}

	private static MessageDigest digest(String algorithm) {
		try {
			return MessageDigest.getInstance(algorithm);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("Required digest is unavailable: " + algorithm, e);
		}
	}
}
