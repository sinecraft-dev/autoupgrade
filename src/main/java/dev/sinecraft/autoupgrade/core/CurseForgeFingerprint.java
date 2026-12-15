package dev.sinecraft.autoupgrade.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

public final class CurseForgeFingerprint {
	private static final int MULTIPLIER = 0x5bd1e995;

	private CurseForgeFingerprint() {
	}

	public static long compute(Path file) throws IOException {
		long normalizedLength = 0;
		byte[] buffer = new byte[65536];
		try (InputStream in = Files.newInputStream(file)) {
			int read;
			while ((read = in.read(buffer)) != -1) {
				for (int i = 0; i < read; i++) {
					if (!isWhitespace(buffer[i])) {
						normalizedLength++;
					}
				}
			}
		}
		int hash = 1 ^ (int) normalizedLength;
		int chunk = 0;
		int shift = 0;
		try (InputStream in = Files.newInputStream(file)) {
			int read;
			while ((read = in.read(buffer)) != -1) {
				for (int i = 0; i < read; i++) {
					byte value = buffer[i];
					if (isWhitespace(value)) {
						continue;
					}
					chunk |= (value & 0xff) << shift;
					shift += 8;
					if (shift == 32) {
						chunk *= MULTIPLIER;
						chunk ^= chunk >>> 24;
						chunk *= MULTIPLIER;
						hash *= MULTIPLIER;
						hash ^= chunk;
						chunk = 0;
						shift = 0;
					}
				}
			}
		}
		if (shift > 0) {
			hash ^= chunk;
			hash *= MULTIPLIER;
		}
		hash ^= hash >>> 13;
		hash *= MULTIPLIER;
		hash ^= hash >>> 15;
		return Integer.toUnsignedLong(hash);
	}

	private static boolean isWhitespace(byte value) {
		return value == 9 || value == 10 || value == 13 || value == 32;
	}
}
