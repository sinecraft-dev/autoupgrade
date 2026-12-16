package dev.sinecraft.autoupgrade.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

public final class AutoModpackPackPublisher {
	private static final Logger LOGGER = Logger.getLogger("autoupgrade");
	private static final long MAX_HOST_STATE_BYTES = 32L * 1024 * 1024;
	private static final long MAX_PACK_FILE_BYTES = AutoUpgradeConstants.MAX_DOWNLOAD_BYTES;

	private final GameContext context;
	private final Clock clock;

	public AutoModpackPackPublisher(GameContext context, Clock clock) {
		this.context = context;
		this.clock = clock;
	}

	public static final class HostState {
		public int schema = 1;
		public String modpackId;
		public long journalHead;
		public Map<String, AutoModpackManifest.PackFile> files = new LinkedHashMap<>();
		public List<AutoModpackManifest.LedgerEntry> ledger = new ArrayList<>();
		public String contentToken;
		public String policySha1;
		public String updatedAt;

		public void normalize() {
			if (files == null) {
				files = new LinkedHashMap<>();
			}
			if (ledger == null) {
				ledger = new ArrayList<>();
			}
		}
	}

	public record PublishResult(boolean changed, AutoModpackManifest.Head head, Path hostDir, int added, int changedFiles, int removed) {
	}

	public PublishResult publish(AutoUpgradeServerConfig config) throws AutoUpgradeException {
		config.normalize();
		Path hostDir = hostDir(context);
		Path objectsDir = objectsDir(context);
		try {
			Files.createDirectories(objectsDir);
		} catch (IOException e) {
			throw new AutoUpgradeException("server.error.io", IoUtils.safeDetail(e), e);
		}
		HostState state = loadState(hostDir);
		String modpackId = state.modpackId == null || state.modpackId.isBlank() ? newModpackId() : state.modpackId;

		Map<String, AutoModpackManifest.PackFile> scanned = new TreeMap<>();
		for (String relative : collectPackFiles(context.gameDir(), config)) {
			Path file = PathSafety.resolveUnder(context.gameDir(), relative);
			if (!Files.isRegularFile(file) || Files.isSymbolicLink(file)) {
				continue;
			}
			long size;
			try {
				size = Files.size(file);
			} catch (IOException e) {
				LOGGER.log(Level.FINE, "Skipping unreadable pack file {0}", relative);
				continue;
			}
			if (size > MAX_PACK_FILE_BYTES) {
				LOGGER.log(Level.WARNING, "Skipping oversized pack file {0} ({1} bytes)", new Object[]{relative, size});
				continue;
			}
			FileDigest digest = digest(file);
			storeObject(objectsDir, digest.sha1(), file);
			AutoModpackManifest.PackFile packFile = new AutoModpackManifest.PackFile();
			packFile.size = Long.toString(size);
			packFile.editable = false;
			packFile.sha1 = digest.sha1();
			packFile.murmur = Long.toUnsignedString(digest.murmur());
			scanned.put(relative, packFile);
		}

		AutoModpackManifest.Policy policy = new AutoModpackManifest.Policy();
		policy.modpackId = modpackId;
		policy.modpackName = config.modpackName == null ? "" : config.modpackName;
		policy.loader = context.loaderName();
		policy.loaderVersion = context.loaderVersion();
		policy.mcVersion = context.minecraftVersion();
		AutoModpackManifest.Group main = new AutoModpackManifest.Group();
		main.selection = "REQUIRED";
		main.files = new LinkedHashMap<>(scanned);
		policy.groups.put("main", main);

		String policyJson = JsonSupport.GSON.toJson(policy);
		byte[] policyBytes = policyJson.getBytes(StandardCharsets.UTF_8);
		String policySha1 = HashUtils.sha1(policyBytes);
		String contentToken = contentToken(scanned);

		if (contentToken.equals(state.contentToken) && policySha1.equals(state.policySha1) && Files.isRegularFile(hostDir.resolve("head"))) {
			AutoModpackManifest.Head existing = readHead(hostDir);
			if (existing != null) {
				return new PublishResult(false, existing, hostDir, 0, 0, 0);
			}
		}

		try {
			Path policyObject = objectsDir.resolve(policySha1);
			if (!Files.exists(policyObject)) {
				writeBytesAtomic(policyObject, policyBytes);
			}
		} catch (IOException e) {
			throw new AutoUpgradeException("server.error.io", IoUtils.safeDetail(e), e);
		}

		AutoModpackManifest.JournalEntry journalEntry = new AutoModpackManifest.JournalEntry();
		journalEntry.seq = state.journalHead + 1;
		journalEntry.contentToken = contentToken;
		journalEntry.policySha1 = policySha1;
		journalEntry.createdAt = clock.instant().toString();
		journalEntry.notes = "";
		journalEntry.changes = diff(state.files, scanned);
		int added = 0;
		int changedFiles = 0;
		int removed = 0;
		for (AutoModpackManifest.Change change : journalEntry.changes) {
			if (change.fromSize == 0) {
				added++;
			} else if (change.toSha1 == null) {
				removed++;
			} else {
				changedFiles++;
			}
		}

		List<AutoModpackManifest.LedgerEntry> ledger = updateLedger(state, modpackId, scanned);
		AutoModpackManifest.Head head = new AutoModpackManifest.Head();
		head.contentToken = contentToken;
		head.policySha1 = policySha1;
		head.createdAt = journalEntry.createdAt;
		head.journalHead = journalEntry.seq;
		head.waitingMusicSha1 = "";
		AutoModpackManifest.OwnershipLedger ownership = new AutoModpackManifest.OwnershipLedger();
		ownership.modpackId = modpackId;
		ownership.entries = ledger;
		ownership.digest = ledgerDigest(ledger);
		head.ownershipLedger = ownership;
		head.policy = policy;

		try {
			appendJournal(hostDir.resolve("journal"), JsonSupport.COMPACT_GSON.toJson(journalEntry) + "\n");
			writeBytesAtomic(hostDir.resolve("head"), JsonSupport.COMPACT_GSON.toJson(head).getBytes(StandardCharsets.UTF_8));
			state.modpackId = modpackId;
			state.journalHead = journalEntry.seq;
			state.files = scanned;
			state.ledger = ledger;
			state.contentToken = contentToken;
			state.policySha1 = policySha1;
			state.updatedAt = journalEntry.createdAt;
			saveState(hostDir, state);
		} catch (IOException e) {
			throw new AutoUpgradeException("server.error.io", IoUtils.safeDetail(e), e);
		}
		return new PublishResult(true, head, hostDir, added, changedFiles, removed);
	}

	public static Path hostDir(GameContext context) {
		return context.autoupgradeDir().resolve("automodpack-host");
	}

	public static Path objectsDir(GameContext context) {
		return hostDir(context).resolve("objects");
	}

	public static AutoModpackManifest.Head readHead(Path hostDir) {
		Path file = hostDir.resolve("head");
		if (!Files.isRegularFile(file)) {
			return null;
		}
		try {
			String json = Files.readString(file, StandardCharsets.UTF_8);
			if (json.length() > AutoUpgradeConstants.MAX_MANIFEST_BYTES) {
				return null;
			}
			AutoModpackManifest.Head head = JsonSupport.COMPACT_GSON.fromJson(json, AutoModpackManifest.Head.class);
			if (head == null || head.policy == null || head.contentToken == null) {
				return null;
			}
			return head;
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	public static List<String> collectPackFiles(Path gameDir, AutoUpgradeServerConfig config) throws AutoUpgradeException {
		config.normalize();
		Path root = gameDir.toAbsolutePath().normalize();
		Set<String> result = new LinkedHashSet<>();
		List<String> excludes = new ArrayList<>();
		for (String exclude : config.excludePaths) {
			if (exclude != null && !exclude.isBlank()) {
				excludes.add(exclude.replace('\\', '/').replaceAll("^/+", ""));
			}
		}
		for (String directory : config.includeDirectories) {
			if (directory == null || directory.isBlank()) {
				continue;
			}
			String normalizedDir = directory.replace('\\', '/').replaceAll("/+$", "");
			Path base;
			try {
				base = PathSafety.resolveUnder(root, normalizedDir);
			} catch (AutoUpgradeException e) {
				continue;
			}
			if (!Files.isDirectory(base) || Files.isSymbolicLink(base)) {
				continue;
			}
			try (Stream<Path> walk = Files.walk(base)) {
				walk.filter(path -> Files.isRegularFile(path) && !Files.isSymbolicLink(path))
					.forEach(path -> {
						String relative = root.relativize(path).toString().replace('\\', '/');
						if (isExcluded(relative, excludes) || hasHiddenSegment(relative)) {
							return;
						}
						if ("mods/automodpack-generated.jar".equals(relative) || "automodpack-content.json".equals(relative)) {
							return;
						}
						if (relative.startsWith("config/autoupgrade") && relative.endsWith(".json")) {
							return;
						}
						try {
							PathSafety.validateRelativePath(relative);
							result.add(relative);
						} catch (AutoUpgradeException e) {
							LOGGER.log(Level.FINE, "Skipping unsupported pack path {0}", relative);
						}
					});
			} catch (IOException e) {
				LOGGER.log(Level.FINE, "Could not scan pack directory {0} ({1})", new Object[]{normalizedDir, e.getClass().getSimpleName()});
			}
		}
		List<String> sorted = new ArrayList<>(result);
		Collections.sort(sorted);
		return sorted;
	}

	private static boolean isExcluded(String relative, List<String> excludes) {
		for (String exclude : excludes) {
			if (exclude.endsWith("/")) {
				if (relative.startsWith(exclude)) {
					return true;
				}
			} else if (relative.equals(exclude) || relative.startsWith(exclude + "/")) {
				return true;
			}
		}
		return false;
	}

	private static boolean hasHiddenSegment(String relative) {
		for (String segment : relative.split("/")) {
			if (segment.startsWith(".")) {
				return true;
			}
		}
		return false;
	}

	private static HostState loadState(Path hostDir) {
		Path file = hostDir.resolve("state.json");
		if (!Files.exists(file)) {
			return new HostState();
		}
		try {
			HostState state = JsonSupport.read(file, HostState.class, MAX_HOST_STATE_BYTES);
			state.normalize();
			return state;
		} catch (IOException | RuntimeException e) {
			LOGGER.log(Level.WARNING, "Could not read AutoModpack host state; a new publication will be created ({0})", e.getClass().getSimpleName());
			return new HostState();
		}
	}

	private static void saveState(Path hostDir, HostState state) throws IOException {
		state.normalize();
		IoUtils.atomicWriteString(hostDir.resolve("state.json"), JsonSupport.GSON.toJson(state));
	}

	private static String newModpackId() {
		String value = UUID.randomUUID().toString().replace("-", "").toLowerCase(Locale.ROOT);
		return value.substring(0, 7);
	}

	private static List<AutoModpackManifest.Change> diff(Map<String, AutoModpackManifest.PackFile> previous, Map<String, AutoModpackManifest.PackFile> next) {
		Map<String, AutoModpackManifest.PackFile> oldFiles = previous == null ? Map.of() : previous;
		Set<String> paths = new LinkedHashSet<>();
		paths.addAll(oldFiles.keySet());
		paths.addAll(next.keySet());
		List<String> sorted = new ArrayList<>(paths);
		Collections.sort(sorted);
		List<AutoModpackManifest.Change> changes = new ArrayList<>();
		for (String path : sorted) {
			AutoModpackManifest.PackFile oldFile = oldFiles.get(path);
			AutoModpackManifest.PackFile newFile = next.get(path);
			if (oldFile == null && newFile != null) {
				AutoModpackManifest.Change change = new AutoModpackManifest.Change();
				change.path = path;
				change.fromSize = 0;
				change.toSha1 = newFile.sha1;
				change.toSize = parseLong(newFile.size);
				changes.add(change);
			} else if (oldFile != null && newFile == null) {
				AutoModpackManifest.Change change = new AutoModpackManifest.Change();
				change.path = path;
				change.fromSize = parseLong(oldFile.size);
				change.toSha1 = null;
				change.toSize = 0;
				changes.add(change);
			} else if (oldFile != null && newFile != null && !oldFile.sha1.equals(newFile.sha1)) {
				AutoModpackManifest.Change change = new AutoModpackManifest.Change();
				change.path = path;
				change.fromSize = parseLong(oldFile.size);
				change.toSha1 = newFile.sha1;
				change.toSize = parseLong(newFile.size);
				changes.add(change);
			}
		}
		return changes;
	}

	private static long parseLong(String value) {
		try {
			return value == null ? 0 : Long.parseLong(value);
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	private static List<AutoModpackManifest.LedgerEntry> updateLedger(HostState state, String modpackId, Map<String, AutoModpackManifest.PackFile> files) {
		Map<String, AutoModpackManifest.LedgerEntry> entries = new TreeMap<>();
		for (AutoModpackManifest.LedgerEntry existing : state.ledger) {
			if (existing != null && existing.logicalPath != null) {
				existing.currentStatus = "REMOVED";
				entries.put(existing.logicalPath, existing);
			}
		}
		for (Map.Entry<String, AutoModpackManifest.PackFile> file : files.entrySet()) {
			AutoModpackManifest.LedgerEntry entry = entries.get(file.getKey());
			if (entry == null) {
				entry = new AutoModpackManifest.LedgerEntry();
				entry.logicalPath = file.getKey();
				entries.put(file.getKey(), entry);
			}
			entry.currentStatus = "PRESENT";
			if (!entry.historicalGroupIds.contains("main")) {
				entry.historicalGroupIds.add("main");
			}
			AutoModpackManifest.HashSize hash = new AutoModpackManifest.HashSize();
			hash.sha1 = file.getValue().sha1;
			hash.size = parseLong(file.getValue().size);
			boolean known = false;
			for (AutoModpackManifest.HashSize existing : entry.historicalHashes) {
				if (existing.sha1.equals(hash.sha1) && existing.size == hash.size) {
					known = true;
					break;
				}
			}
			if (!known) {
				entry.historicalHashes.add(hash);
			}
		}
		return new ArrayList<>(entries.values());
	}

	private static String ledgerDigest(List<AutoModpackManifest.LedgerEntry> entries) {
		StringBuilder builder = new StringBuilder();
		for (AutoModpackManifest.LedgerEntry entry : entries) {
			builder.append(entry.logicalPath).append('|').append(entry.currentStatus);
			for (AutoModpackManifest.HashSize hash : entry.historicalHashes) {
				builder.append('|').append(hash.sha1).append(':').append(hash.size);
			}
			builder.append('\n');
		}
		return HashUtils.sha1(builder.toString().getBytes(StandardCharsets.UTF_8));
	}

	private static String contentToken(Map<String, AutoModpackManifest.PackFile> files) {
		StringBuilder builder = new StringBuilder();
		for (Map.Entry<String, AutoModpackManifest.PackFile> entry : files.entrySet()) {
			builder.append(entry.getKey()).append('\n')
				.append(entry.getValue().sha1).append('\n')
				.append(entry.getValue().size).append('\n');
		}
		return HashUtils.sha1(builder.toString().getBytes(StandardCharsets.UTF_8));
	}

	private static void appendJournal(Path journal, String line) throws IOException {
		Files.createDirectories(journal.getParent());
		Path temp = IoUtils.stagingSibling(journal);
		try {
			StringBuilder content = new StringBuilder();
			if (Files.exists(journal)) {
				String existing = Files.readString(journal, StandardCharsets.UTF_8);
				content.append(existing);
				if (!existing.isEmpty() && !existing.endsWith("\n")) {
					content.append('\n');
				}
			}
			content.append(line);
			Files.writeString(temp, content.toString(), StandardCharsets.UTF_8);
			IoUtils.atomicMove(temp, journal);
		} finally {
			Files.deleteIfExists(temp);
		}
	}

	private static void writeBytesAtomic(Path target, byte[] bytes) throws IOException {
		Files.createDirectories(target.getParent());
		Path temp = IoUtils.stagingSibling(target);
		try {
			Files.write(temp, bytes);
			IoUtils.atomicMove(temp, target);
		} finally {
			Files.deleteIfExists(temp);
		}
	}

	private static void storeObject(Path objectsDir, String sha1, Path source) throws AutoUpgradeException {
		Path target = objectsDir.resolve(sha1);
		if (Files.isRegularFile(target) && !Files.isSymbolicLink(target)) {
			try {
				if (Files.size(target) == Files.size(source)) {
					return;
				}
			} catch (IOException ignored) {
			}
		}
		try {
			Files.createDirectories(objectsDir);
			Path temp = IoUtils.stagingSibling(target);
			try {
				Files.copy(source, temp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
				IoUtils.atomicMove(temp, target);
			} finally {
				Files.deleteIfExists(temp);
			}
		} catch (IOException e) {
			throw new AutoUpgradeException("server.error.io", IoUtils.safeDetail(e), e);
		}
	}

	private record FileDigest(String sha1, int murmur) {
	}

	private static FileDigest digest(Path file) throws AutoUpgradeException {
		MessageDigest sha1;
		try {
			sha1 = MessageDigest.getInstance("SHA-1");
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-1 is unavailable", e);
		}
		int h1 = 0;
		int length = 0;
		byte[] tail = new byte[4];
		int tailLength = 0;
		byte[] buffer = new byte[65536];
		try (InputStream in = Files.newInputStream(file)) {
			int read;
			while ((read = in.read(buffer)) != -1) {
				sha1.update(buffer, 0, read);
				length += read;
				int offset = 0;
				if (tailLength > 0) {
					int need = 4 - tailLength;
					int take = Math.min(need, read);
					System.arraycopy(buffer, 0, tail, tailLength, take);
					tailLength += take;
					offset += take;
					if (tailLength == 4) {
						h1 = murmurBlock(h1, ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN).getInt());
						tailLength = 0;
					}
				}
				while (offset + 4 <= read) {
					int k = (buffer[offset] & 0xFF)
						| ((buffer[offset + 1] & 0xFF) << 8)
						| ((buffer[offset + 2] & 0xFF) << 16)
						| ((buffer[offset + 3] & 0xFF) << 24);
					h1 = murmurBlock(h1, k);
					offset += 4;
				}
				if (offset < read) {
					tailLength = read - offset;
					System.arraycopy(buffer, offset, tail, 0, tailLength);
				}
			}
		} catch (IOException e) {
			throw new AutoUpgradeException("server.error.io", IoUtils.safeDetail(e), e);
		}
		int k1 = 0;
		for (int i = tailLength - 1; i >= 0; i--) {
			k1 = (k1 << 8) ^ (tail[i] & 0xFF);
		}
		if (tailLength > 0) {
			k1 *= 0xcc9e2d51;
			k1 = Integer.rotateLeft(k1, 15);
			k1 *= 0x1b873593;
			h1 ^= k1;
		}
		h1 ^= length;
		h1 ^= h1 >>> 16;
		h1 *= 0x85ebca6b;
		h1 ^= h1 >>> 13;
		h1 *= 0xc2b2ae35;
		h1 ^= h1 >>> 16;
		return new FileDigest(HashUtils.hex(sha1.digest()), h1);
	}

	private static int murmurBlock(int h1, int k1) {
		k1 *= 0xcc9e2d51;
		k1 = Integer.rotateLeft(k1, 15);
		k1 *= 0x1b873593;
		h1 ^= k1;
		h1 = Integer.rotateLeft(h1, 13);
		h1 = h1 * 5 + 0xe6546b64;
		return h1;
	}
}
