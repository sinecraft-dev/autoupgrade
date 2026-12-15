package dev.sinecraft.autoupgrade.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

public final class BackupManager {
	private final GameContext context;
	private final boolean enabled;
	private final Path backupRoot;
	private final Set<Path> copied = new HashSet<>();

	public BackupManager(GameContext context, boolean enabled, String operation, Instant now) {
		this.context = context;
		this.enabled = enabled;
		this.backupRoot = context.backupsDir().resolve(operation + "-" + IoUtils.fileTimestamp(now));
	}

	public boolean enabled() {
		return enabled;
	}

	public Path backupRoot() {
		return backupRoot;
	}

	public boolean hasBackups() {
		return !copied.isEmpty();
	}

	public Optional<Path> backupExisting(Path target) throws IOException {
		if (!enabled || !Files.isRegularFile(target) || Files.isSymbolicLink(target)) {
			return Optional.empty();
		}
		Path normalized = target.toAbsolutePath().normalize();
		if (!normalized.startsWith(context.gameDir())) {
			throw new IOException("Backup target is outside the game directory");
		}
		Path relative = context.gameDir().relativize(normalized);
		Path destination = backupRoot.resolve(relative.toString());
		if (!destination.toAbsolutePath().normalize().startsWith(backupRoot.toAbsolutePath().normalize())) {
			throw new IOException("Invalid backup path");
		}
		if (!copied.add(normalized)) {
			return Optional.of(destination);
		}
		Files.createDirectories(destination.getParent());
		Files.copy(normalized, destination, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
		return Optional.of(destination);
	}
}
