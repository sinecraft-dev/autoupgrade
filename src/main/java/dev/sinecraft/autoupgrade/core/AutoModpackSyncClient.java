package dev.sinecraft.autoupgrade.core;

import com.google.gson.JsonParseException;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Client side of the AutoModpack v5 HTTP sync contract: reads /head, resolves the
 * required groups, compares SHA-1 hashes with the local instance and (after the
 * caller confirms) downloads missing objects and installs them with backups.
 */
public final class AutoModpackSyncClient {
	private static final Logger LOGGER = Logger.getLogger("autoupgrade");
	public static final String TOKEN_ENV = "AUTOUPGRADE_SERVER_SYNC_TOKEN";
	private static final long MAX_HEAD_BYTES = 32L * 1024 * 1024;
	private static final int DOWNLOAD_ATTEMPTS = 3;

	private final GameContext context;
	private final Clock clock;

	public AutoModpackSyncClient(GameContext context, Clock clock) {
		this.context = context;
		this.clock = clock;
	}

	public static final class SyncFile {
		public String path;
		public String sha1;
		public long size;
		public String localSha1;
		public String action;

		public static final String INSTALL = "install";
		public static final String UPDATE = "update";
		public static final String UP_TO_DATE = "up_to_date";
		public static final String REMOVE = "remove";
	}

	public static final class SyncOffer {
		public String baseUrl;
		public String modpackId;
		public String modpackName;
		public String contentToken;
		public String policySha1;
		public String mcVersion;
		public String loader;
		public String journalHead;
		public List<String> selectedGroups = new ArrayList<>();
		public List<SyncFile> files = new ArrayList<>();
		public List<SyncFile> removals = new ArrayList<>();
		public int toInstall;
		public int toUpdate;
		public int toRemove;
		public int upToDate;
		public boolean unchanged;

		public boolean hasChanges() {
			return toInstall > 0 || toUpdate > 0 || toRemove > 0;
		}

		public List<SyncFile> changedFiles() {
			List<SyncFile> result = new ArrayList<>();
			for (SyncFile file : files) {
				if (!SyncFile.UP_TO_DATE.equals(file.action)) {
					result.add(file);
				}
			}
			return result;
		}
	}

	public static final class SyncState {
		public int schema = 1;
		public String serverUrl;
		public String contentToken;
		public String policySha1;
		public Map<String, String> installed = new LinkedHashMap<>();

		public void normalize() {
			if (installed == null) {
				installed = new LinkedHashMap<>();
			}
		}
	}

	public static String normalizeBaseUrl(String value) throws AutoUpgradeException {
		if (value == null || value.isBlank()) {
			throw new AutoUpgradeException("server-sync.error.no_url");
		}
		String trimmed = value.trim();
		int hash = trimmed.indexOf('#');
		if (hash >= 0) {
			trimmed = trimmed.substring(0, hash);
		}
		if (!trimmed.contains("://")) {
			trimmed = "http://" + trimmed;
		}
		while (trimmed.endsWith("/")) {
			trimmed = trimmed.substring(0, trimmed.length() - 1);
		}
		try {
			URI uri = new URI(trimmed);
			String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
			if (!"http".equals(scheme) && !"https".equals(scheme)) {
				throw new AutoUpgradeException("server-sync.error.invalid_url", value);
			}
			if (uri.getHost() == null || uri.getHost().isBlank()) {
				throw new AutoUpgradeException("server-sync.error.invalid_url", value);
			}
			return trimmed;
		} catch (URISyntaxException e) {
			throw new AutoUpgradeException("server-sync.error.invalid_url", value);
		}
	}

	public static String resolveBearerToken() {
		String token = System.getenv(TOKEN_ENV);
		return token == null ? "" : token.trim();
	}

	public Path stateFile() {
		return context.autoupgradeDir().resolve("server-sync-state.json");
	}

	public SyncState loadState() {
		Path file = stateFile();
		if (!Files.exists(file)) {
			return new SyncState();
		}
		try {
			SyncState state = JsonSupport.read(file, SyncState.class, MAX_HEAD_BYTES);
			state.normalize();
			return state;
		} catch (IOException | RuntimeException e) {
			LOGGER.log(Level.WARNING, "Could not read server sync state; starting fresh ({0})", e.getClass().getSimpleName());
			return new SyncState();
		}
	}

	public SyncOffer check(String baseUrl, String bearerToken) throws AutoUpgradeException {
		String base = normalizeBaseUrl(baseUrl);
		String token = bearerToken == null ? "" : bearerToken;
		HttpClient http = newClient();
		byte[] headBytes = fetchJson(http, base, AutoModpackManifest.HEAD_ROUTE, token);
		AutoModpackManifest.Head head;
		try {
			head = JsonSupport.COMPACT_GSON.fromJson(new String(headBytes, StandardCharsets.UTF_8), AutoModpackManifest.Head.class);
		} catch (RuntimeException e) {
			throw new AutoUpgradeException("server-sync.error.invalid_manifest", IoUtils.safeDetail(e));
		}
		if (head == null || head.policy == null || head.policy.groups == null) {
			throw new AutoUpgradeException("server-sync.error.invalid_manifest", "head document is incomplete");
		}
		if (head.contentToken == null || head.contentToken.isBlank() || head.policySha1 == null || head.policySha1.isBlank()) {
			throw new AutoUpgradeException("server-sync.error.invalid_manifest", "missing content token");
		}
		AutoModpackManifest.Policy policy = head.policy;
		if (policy.loader != null && !policy.loader.isBlank() && !policy.loader.equalsIgnoreCase(context.loaderName())) {
			throw new AutoUpgradeException("server-sync.error.platform_mismatch", policy.loader + "/" + policy.mcVersion + " != " + context.loaderName() + "/" + context.minecraftVersion());
		}
		if (policy.mcVersion != null && !policy.mcVersion.isBlank() && !policy.mcVersion.equals(context.minecraftVersion())) {
			throw new AutoUpgradeException("server-sync.error.platform_mismatch", policy.loader + "/" + policy.mcVersion + " != " + context.loaderName() + "/" + context.minecraftVersion());
		}

		SyncOffer offer = new SyncOffer();
		offer.baseUrl = base;
		offer.modpackId = policy.modpackId;
		offer.modpackName = policy.modpackName == null ? "" : policy.modpackName;
		offer.contentToken = head.contentToken;
		offer.policySha1 = head.policySha1;
		offer.mcVersion = policy.mcVersion;
		offer.loader = policy.loader;
		offer.journalHead = Long.toString(head.journalHead);

		Map<String, AutoModpackManifest.PackFile> selected = resolveSelection(policy, offer.selectedGroups);
		SyncState state = loadState();
		Set<String> knownPaths = new LinkedHashSet<>();
		for (Map.Entry<String, AutoModpackManifest.PackFile> entry : selected.entrySet()) {
			String logicalPath = entry.getKey();
			PathSafety.validateRelativePath(logicalPath);
			AutoModpackManifest.PackFile packFile = entry.getValue();
			if (packFile == null || packFile.sha1 == null || !HashUtils.isHex(packFile.sha1, 40)) {
				throw new AutoUpgradeException("server-sync.error.invalid_manifest", "bad file hash for " + logicalPath);
			}
			long size;
			try {
				size = Long.parseLong(packFile.size);
			} catch (NumberFormatException e) {
				throw new AutoUpgradeException("server-sync.error.invalid_manifest", "bad file size for " + logicalPath);
			}
			if (size < 0 || size > AutoUpgradeConstants.MAX_DOWNLOAD_BYTES) {
				throw new AutoUpgradeException("server-sync.error.invalid_manifest", "file too large: " + logicalPath);
			}
			knownPaths.add(logicalPath);
			Path local = PathSafety.resolveUnder(context.gameDir(), logicalPath);
			SyncFile syncFile = new SyncFile();
			syncFile.path = logicalPath;
			syncFile.sha1 = packFile.sha1.toLowerCase(Locale.ROOT);
			syncFile.size = size;
			if (Files.isRegularFile(local) && !Files.isSymbolicLink(local)) {
				try {
					if (Files.size(local) == size) {
						String localSha1 = HashUtils.sha1(local).toLowerCase(Locale.ROOT);
						syncFile.localSha1 = localSha1;
						if (localSha1.equals(syncFile.sha1)) {
							syncFile.action = SyncFile.UP_TO_DATE;
						} else {
							syncFile.action = SyncFile.UPDATE;
						}
					} else {
						syncFile.action = SyncFile.UPDATE;
					}
				} catch (IOException e) {
					syncFile.action = SyncFile.UPDATE;
				}
			} else {
				syncFile.action = SyncFile.INSTALL;
			}
			if (SyncFile.UP_TO_DATE.equals(syncFile.action)) {
				offer.upToDate++;
			} else if (SyncFile.UPDATE.equals(syncFile.action)) {
				offer.toUpdate++;
			} else {
				offer.toInstall++;
			}
			offer.files.add(syncFile);
		}

		for (Map.Entry<String, String> installed : state.installed.entrySet()) {
			String logicalPath = installed.getKey();
			if (knownPaths.contains(logicalPath)) {
				continue;
			}
			try {
				PathSafety.validateRelativePath(logicalPath);
				Path local = PathSafety.resolveUnder(context.gameDir(), logicalPath);
				if (!Files.isRegularFile(local) || Files.isSymbolicLink(local)) {
					continue;
				}
				String currentSha1 = HashUtils.sha1(local).toLowerCase(Locale.ROOT);
				if (currentSha1.equals(installed.getValue())) {
					SyncFile removal = new SyncFile();
					removal.path = logicalPath;
					removal.sha1 = installed.getValue();
					removal.action = SyncFile.REMOVE;
					offer.removals.add(removal);
					offer.toRemove++;
				}
			} catch (AutoUpgradeException | IOException e) {
				LOGGER.log(Level.FINE, "Skipping removal check for {0}", logicalPath);
			}
		}

		offer.unchanged = !offer.hasChanges() && base.equals(state.serverUrl) && head.contentToken.equals(state.contentToken);
		return offer;
	}

	private Map<String, AutoModpackManifest.PackFile> resolveSelection(AutoModpackManifest.Policy policy, List<String> selectedGroupIds) throws AutoUpgradeException {
		Map<String, AutoModpackManifest.Group> groups = policy.groups;
		Set<String> selected = new LinkedHashSet<>();
		boolean added = true;
		for (Map.Entry<String, AutoModpackManifest.Group> entry : groups.entrySet()) {
			AutoModpackManifest.Group group = entry.getValue();
			if (group == null) {
				continue;
			}
			String selection = group.selection == null ? "REQUIRED" : group.selection.toUpperCase(Locale.ROOT);
			if (("REQUIRED".equals(selection) || "AUTOMATIC".equals(selection)) && compatible(group)) {
				selected.add(entry.getKey());
			}
		}
		while (added) {
			added = false;
			for (String id : new ArrayList<>(selected)) {
				AutoModpackManifest.Group group = groups.get(id);
				if (group == null || group.requires == null) {
					continue;
				}
				for (String required : group.requires) {
					AutoModpackManifest.Group dependency = groups.get(required);
					if (dependency == null) {
						throw new AutoUpgradeException("server-sync.error.invalid_manifest", "missing required group " + required);
					}
					if (selected.add(required)) {
						added = true;
					}
				}
			}
		}
		for (String id : selected) {
			AutoModpackManifest.Group group = groups.get(id);
			if (group == null || group.conflicts == null) {
				continue;
			}
			for (String conflict : group.conflicts) {
				if (selected.contains(conflict) && !conflict.equals(id)) {
					throw new AutoUpgradeException("server-sync.error.group_conflict", id + " <-> " + conflict);
				}
			}
		}
		Map<String, AutoModpackManifest.PackFile> files = new LinkedHashMap<>();
		for (String id : selected) {
			selectedGroupIds.add(id);
			AutoModpackManifest.Group group = groups.get(id);
			if (group == null || group.files == null) {
				continue;
			}
			for (Map.Entry<String, AutoModpackManifest.PackFile> file : group.files.entrySet()) {
				AutoModpackManifest.PackFile existing = files.get(file.getKey());
				if (existing != null && file.getValue() != null && !String.valueOf(existing.sha1).equalsIgnoreCase(String.valueOf(file.getValue().sha1))) {
					throw new AutoUpgradeException("server-sync.error.group_conflict", "file " + file.getKey() + " differs between selected groups");
				}
				files.put(file.getKey(), file.getValue());
			}
		}
		Collections.sort(selectedGroupIds);
		return files;
	}

	private boolean compatible(AutoModpackManifest.Group group) {
		if (group.compatiblePlatforms == null || group.compatiblePlatforms.isEmpty()) {
			return true;
		}
		boolean recognized = false;
		for (Object platform : group.compatiblePlatforms) {
			if (!(platform instanceof Map<?, ?> map)) {
				continue;
			}
			Map<?, ?> values = map;
			String loader = stringValue(values, "loader");
			String mcVersion = stringValue(values, "mcVersion", "minecraftVersion", "mc_version", "minecraft_version");
			String loaderVersion = stringValue(values, "loaderVersion", "loader_version");
			if (loader == null && mcVersion == null && loaderVersion == null) {
				continue;
			}
			recognized = true;
			boolean loaderMatches = loader == null || loader.equalsIgnoreCase(context.loaderName());
			boolean mcMatches = mcVersion == null || mcVersion.equals(context.minecraftVersion());
			boolean loaderVersionMatches = loaderVersion == null || loaderVersion.equalsIgnoreCase(context.loaderVersion());
			if (loaderMatches && mcMatches && loaderVersionMatches) {
				return true;
			}
		}
		return !recognized;
	}

	private static String stringValue(Map<?, ?> map, String... keys) {
		for (String key : keys) {
			Object value = map.get(key);
			if (value instanceof String text && !text.isBlank()) {
				return text;
			}
		}
		return null;
	}

	public OperationReport apply(SyncOffer offer, AutoUpgradeConfig config, String bearerToken) throws AutoUpgradeException {
		if (offer == null || offer.baseUrl == null) {
			throw new AutoUpgradeException("server-sync.error.invalid_manifest", "no sync offer");
		}
		Instant started = clock.instant();
		OperationReport report = OperationReport.create("server_sync", started);
		report.bundleName = offer.modpackName == null || offer.modpackName.isBlank() ? offer.baseUrl : offer.modpackName;
		Path staging = context.stagingDir().resolve("server-sync-" + IoUtils.fileTimestamp(started) + "-" + UUID.randomUUID().toString().substring(0, 8));
		SyncState state = loadState();
		BackupManager backup = new BackupManager(context, config.backupOldFiles, "server-sync", started);
		HttpClient http = newClient();
		String token = bearerToken == null ? "" : bearerToken;
		try {
			Files.createDirectories(staging);
			for (SyncFile file : offer.changedFiles()) {
				if (SyncFile.UP_TO_DATE.equals(file.action)) {
					continue;
				}
				try {
					Path target = PathSafety.resolveUnder(context.gameDir(), file.path);
					Path staged = staging.resolve(UUID.randomUUID().toString().replace("-", "") + ".part");
					downloadObject(http, offer.baseUrl, file, token, staged);
					verifyStaged(staged, file);
					boolean existed = Files.isRegularFile(target);
					backup.backupExisting(target);
					IoUtils.atomicMove(staged, target);
					ReportItem item = ReportItem.update(PathSafety.basename(file.path), file.path, existed ? file.localSha1 : null, file.sha1,
						existed ? "autoupgrade.reason.server_sync_updated" : "autoupgrade.reason.server_sync_installed", offer.modpackId);
					item.newVersion = file.sha1;
					if (existed) {
						report.updated.add(item);
					} else {
						report.installed.add(item);
					}
					state.installed.put(file.path, file.sha1);
					if (file.path.startsWith("mods/") && file.path.endsWith(".jar")) {
						report.restartRequired.add(ReportItem.of(PathSafety.basename(file.path), file.path, "autoupgrade.reason.server_sync_pending_restart", offer.modpackId));
					}
				} catch (IOException | AutoUpgradeException e) {
					report.failed.add(ReportItem.of(PathSafety.basename(file.path), file.path, "server-sync.reason.download_failed", safeDetail(e)));
				}
			}
			for (SyncFile removal : offer.removals) {
				try {
					Path target = PathSafety.resolveUnder(context.gameDir(), removal.path);
					if (!Files.isRegularFile(target) || Files.isSymbolicLink(target)) {
						state.installed.remove(removal.path);
						continue;
					}
					backup.backupExisting(target);
					Files.delete(target);
					state.installed.remove(removal.path);
					report.updated.add(ReportItem.update(PathSafety.basename(removal.path), removal.path, removal.sha1, null,
						"autoupgrade.reason.server_sync_removed", offer.modpackId));
					if (removal.path.startsWith("mods/") && removal.path.endsWith(".jar")) {
						report.restartRequired.add(ReportItem.of(PathSafety.basename(removal.path), removal.path, "autoupgrade.reason.server_sync_pending_restart", offer.modpackId));
					}
				} catch (IOException | AutoUpgradeException e) {
					report.failed.add(ReportItem.of(PathSafety.basename(removal.path), removal.path, "server-sync.reason.download_failed", safeDetail(e)));
				}
			}
			for (SyncFile file : offer.files) {
				if (SyncFile.UP_TO_DATE.equals(file.action)) {
					state.installed.put(file.path, file.sha1);
				}
			}
			for (Map.Entry<String, String> installed : new ArrayList<>(state.installed.entrySet())) {
				if (offer.files.stream().noneMatch(file -> file.path.equals(installed.getKey()))
					&& offer.removals.stream().noneMatch(removal -> removal.path.equals(installed.getKey()))) {
					state.installed.remove(installed.getKey());
				}
			}
			report.finish(clock.instant());
			if (!report.failed.isEmpty()) {
				report.status = report.updated.isEmpty() && report.installed.isEmpty() ? OperationReport.STATUS_FAILED : OperationReport.STATUS_PARTIAL;
			}
			if (report.failed.isEmpty() || !offer.hasChanges()) {
				state.serverUrl = offer.baseUrl;
				state.contentToken = offer.contentToken;
				state.policySha1 = offer.policySha1;
			}
			saveState(state);
			return report;
		} catch (IOException e) {
			throw new AutoUpgradeException("server-sync.error.io", IoUtils.safeDetail(e), e);
		} finally {
			IoUtils.deleteRecursively(staging);
		}
	}

	private void saveState(SyncState state) {
		state.normalize();
		try {
			IoUtils.atomicWriteString(stateFile(), JsonSupport.GSON.toJson(state));
		} catch (IOException e) {
			LOGGER.log(Level.WARNING, "Could not save server sync state ({0})", e.getClass().getSimpleName());
		}
	}

	private static void verifyStaged(Path staged, SyncFile expected) throws AutoUpgradeException, IOException {
		long actualSize = Files.size(staged);
		if (actualSize != expected.size) {
			throw new AutoUpgradeException("server-sync.error.verify_failed", expected.path + " size " + actualSize + " != " + expected.size);
		}
		String sha1 = HashUtils.sha1(staged).toLowerCase(Locale.ROOT);
		if (!HashUtils.verifyHex(expected.sha1, sha1)) {
			throw new AutoUpgradeException("server-sync.error.verify_failed", expected.path + " sha1 " + sha1);
		}
	}

	private static void downloadObject(HttpClient http, String baseUrl, SyncFile file, String token, Path destination) throws AutoUpgradeException {
		String url = baseUrl + AutoModpackManifest.OBJECTS_ROUTE + file.sha1;
		AutoUpgradeException last = null;
		for (int attempt = 1; attempt <= DOWNLOAD_ATTEMPTS; attempt++) {
			try {
				HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
					.timeout(Duration.ofMinutes(5))
					.header("User-Agent", AutoUpgradeConstants.USER_AGENT)
					.GET();
				if (token != null && !token.isBlank()) {
					builder.header("Authorization", "Bearer " + token);
				}
				HttpResponse<InputStream> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
				int status = response.statusCode();
				if (status != 200) {
					try (InputStream ignored = response.body()) {
					}
					AutoUpgradeException failure = new AutoUpgradeException("server-sync.reason.download_failed", file.path + " -> HTTP " + status, status >= 500 || status == 429);
					if (!(status >= 500 || status == 429) || attempt == DOWNLOAD_ATTEMPTS) {
						throw failure;
					}
					last = failure;
				} else {
					try (InputStream in = response.body(); OutputStream out = Files.newOutputStream(destination)) {
						IoUtils.copyLimited(in, out, AutoUpgradeConstants.MAX_DOWNLOAD_BYTES);
					}
					return;
				}
			} catch (IOException e) {
				last = new AutoUpgradeException("server-sync.reason.download_failed", file.path + ": " + e.getClass().getSimpleName(), true);
				if (attempt == DOWNLOAD_ATTEMPTS) {
					throw last;
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new AutoUpgradeException("server-sync.reason.download_failed", file.path + ": interrupted");
			}
			try {
				Thread.sleep(400L * attempt);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new AutoUpgradeException("server-sync.reason.download_failed", file.path + ": interrupted");
			}
		}
		throw last == null ? new AutoUpgradeException("server-sync.reason.download_failed", file.path) : last;
	}

	private static HttpClient newClient() {
		return HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(15))
			.followRedirects(HttpClient.Redirect.NORMAL)
			.version(HttpClient.Version.HTTP_1_1)
			.build();
	}

	private static byte[] fetchJson(HttpClient http, String baseUrl, String route, String token) throws AutoUpgradeException {
		String url = baseUrl + route;
		AutoUpgradeException last = null;
		for (int attempt = 1; attempt <= DOWNLOAD_ATTEMPTS; attempt++) {
			try {
				HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
					.timeout(Duration.ofSeconds(30))
					.header("User-Agent", AutoUpgradeConstants.USER_AGENT)
					.header("Accept", "application/json")
					.GET();
				if (token != null && !token.isBlank()) {
					builder.header("Authorization", "Bearer " + token);
				}
				HttpResponse<InputStream> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
				int status = response.statusCode();
				try (InputStream in = response.body()) {
					if (status == 200) {
						return IoUtils.readAllBytesLimited(in, MAX_HEAD_BYTES);
					}
					byte[] ignored = IoUtils.readAllBytesLimited(in, 4096);
					AutoUpgradeException failure = new AutoUpgradeException("server-sync.error.http", route + " -> HTTP " + status, status >= 500 || status == 429);
					if (!(status >= 500 || status == 429) || attempt == DOWNLOAD_ATTEMPTS) {
						throw failure;
					}
					last = failure;
				}
			} catch (IOException e) {
				last = new AutoUpgradeException("server-sync.error.network", route + ": " + e.getClass().getSimpleName(), true);
				if (attempt == DOWNLOAD_ATTEMPTS) {
					throw last;
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new AutoUpgradeException("server-sync.error.network", route + ": interrupted");
			}
			try {
				Thread.sleep(400L * attempt);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new AutoUpgradeException("server-sync.error.network", route + ": interrupted");
			}
		}
		throw last == null ? new AutoUpgradeException("server-sync.error.network", route) : last;
	}

	private static String safeDetail(Exception error) {
		if (error instanceof AutoUpgradeException autoUpgradeException) {
			return autoUpgradeException.detail() == null ? autoUpgradeException.reasonKey() : autoUpgradeException.detail();
		}
		return IoUtils.safeDetail(error);
	}
}
