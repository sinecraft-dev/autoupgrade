package dev.sinecraft.autoupgrade.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.UUID;
import java.util.stream.Stream;

public final class IoUtils {
	private static final DateTimeFormatter FILE_TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC);

	private IoUtils() {
	}

	public static byte[] readAllBytesLimited(InputStream in, long limit) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		copyLimited(in, out, limit);
		return out.toByteArray();
	}

	public static long copyLimited(InputStream in, OutputStream out, long limit) throws IOException {
		byte[] buffer = new byte[65536];
		long total = 0;
		int read;
		while ((read = in.read(buffer)) != -1) {
			total += read;
			if (total > limit) {
				throw new IOException("Entry exceeds size limit of " + limit + " bytes");
			}
			out.write(buffer, 0, read);
		}
		return total;
	}

	public static void atomicMove(Path source, Path target) throws IOException {
		Path parent = target.toAbsolutePath().normalize().getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		if (Files.isDirectory(target)) {
			throw new IOException("Target is a directory: " + target.getFileName());
		}
		try {
			Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	public static void atomicWriteString(Path target, String content) throws IOException {
		Path parent = target.toAbsolutePath().normalize().getParent();
		if (parent != null) {
			Files.createDirectories(parent);
		}
		Path temp = stagingSibling(target);
		try {
			Files.writeString(temp, content, StandardCharsets.UTF_8);
			atomicMove(temp, target);
		} finally {
			Files.deleteIfExists(temp);
		}
	}

	public static Path stagingSibling(Path target) throws IOException {
		Path parent = target.toAbsolutePath().normalize().getParent();
		if (parent == null) {
			throw new IOException("Target has no parent directory");
		}
		Files.createDirectories(parent);
		return parent.resolve("." + target.getFileName() + ".autoupgrade-" + UUID.randomUUID() + ".tmp");
	}

	public static void deleteRecursively(Path path) {
		if (path == null || !Files.exists(path)) {
			return;
		}
		try (Stream<Path> walk = Files.walk(path)) {
			walk.sorted(Comparator.reverseOrder()).forEach(p -> {
				try {
					Files.deleteIfExists(p);
				} catch (IOException ignored) {
				}
			});
		} catch (IOException ignored) {
		}
	}

	public static String fileTimestamp(Instant instant) {
		return FILE_TIMESTAMP.format(instant);
	}

	public static String safeDetail(Throwable error) {
		if (error == null) {
			return null;
		}
		String message = error.getMessage();
		if (message == null || message.isBlank()) {
			return error.getClass().getSimpleName();
		}
		String compact = message.replaceAll("[\\r\\n\\t]+", " ").trim();
		if (compact.length() > 240) {
			compact = compact.substring(0, 240) + "...";
		}
		return error.getClass().getSimpleName() + ": " + compact;
	}
}
