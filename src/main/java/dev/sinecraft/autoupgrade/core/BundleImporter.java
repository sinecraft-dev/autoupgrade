package dev.sinecraft.autoupgrade.core;

import com.google.gson.JsonParseException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

public final class BundleImporter {
	private static final long MAX_TRANSFORM_FILE_BYTES = 32L * 1024 * 1024;

	private final GameContext context;
	private final ModrinthApi api;
	private final Clock clock;

	public BundleImporter(GameContext context, ModrinthApi api, Clock clock) {
		this.context = context;
		this.api = api;
		this.clock = clock;
	}

	public record ImportOutcome(OperationReport report, List<TrackedEntry> tracked, List<PendingRestartItem> pendingRestart) {
	}

	public ImportOutcome importBundle(Path bundleZip, AutoUpgradeConfig config) throws AutoUpgradeException {
		if (bundleZip == null || !Files.isRegularFile(bundleZip)) {
			throw new AutoUpgradeException("bundle.error.not_found", bundleZip == null ? "no path" : bundleZip.getFileName().toString());
		}
		Instant started = clock.instant();
		OperationReport report = OperationReport.create("bundle_import", started);
		report.bundleName = bundleZip.getFileName().toString();
		Path staging = context.stagingDir().resolve("import-" + IoUtils.fileTimestamp(started) + "-" + UUID.randomUUID().toString().substring(0, 8));
		try {
			Files.createDirectories(staging);
		} catch (IOException e) {
			throw new AutoUpgradeException("bundle.error.io", "cannot create staging directory");
		}
		try (ZipFile zip = openZip(bundleZip)) {
			BundleManifest manifest = readManifest(zip);
			preflight(zip, manifest);
			Session session = new Session(zip, manifest, report, config, staging, started);
			session.run();
			report.finish(clock.instant());
			if (!report.failed.isEmpty() && (!report.updated.isEmpty() || !report.installed.isEmpty() || !report.available.isEmpty() || !report.upToDate.isEmpty() || session.rawRestored > 0)) {
				report.status = OperationReport.STATUS_PARTIAL;
			}
			return new ImportOutcome(report, List.copyOf(session.newTracked), List.copyOf(session.pending));
		} catch (AutoUpgradeException e) {
			throw e;
		} catch (IOException e) {
			throw new AutoUpgradeException("bundle.error.corrupt_zip", IoUtils.safeDetail(e), e);
		} catch (RuntimeException e) {
			throw new AutoUpgradeException("bundle.error.import_failed", IoUtils.safeDetail(e), e);
		} finally {
			IoUtils.deleteRecursively(staging);
		}
	}

	private static ZipFile openZip(Path bundleZip) throws AutoUpgradeException {
		try {
			return new ZipFile(bundleZip.toFile());
		} catch (ZipException e) {
			throw new AutoUpgradeException("bundle.error.invalid_zip", IoUtils.safeDetail(e));
		} catch (IOException e) {
			throw new AutoUpgradeException("bundle.error.not_found", IoUtils.safeDetail(e));
		}
	}

	private static BundleManifest readManifest(ZipFile zip) throws AutoUpgradeException {
		ZipEntry entry = zip.getEntry("manifest.json");
		if (entry == null || entry.isDirectory()) {
			throw new AutoUpgradeException("bundle.error.manifest_missing");
		}
		if (entry.getSize() > AutoUpgradeConstants.MAX_MANIFEST_BYTES) {
			throw new AutoUpgradeException("bundle.error.manifest_invalid", "manifest is too large");
		}
		String json;
		try (InputStream in = zip.getInputStream(entry)) {
			byte[] bytes = IoUtils.readAllBytesLimited(in, AutoUpgradeConstants.MAX_MANIFEST_BYTES);
			json = new String(bytes, StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new AutoUpgradeException("bundle.error.corrupt_zip", "cannot read manifest.json");
		}
		BundleManifest manifest;
		try {
			manifest = JsonSupport.GSON.fromJson(json, BundleManifest.class);
		} catch (RuntimeException e) {
			throw new AutoUpgradeException("bundle.error.manifest_invalid", IoUtils.safeDetail(e));
		}
		if (manifest == null) {
			throw new AutoUpgradeException("bundle.error.manifest_invalid", "manifest is empty");
		}
		ManifestValidator.validate(manifest);
		return manifest;
	}

	private static void preflight(ZipFile zip, BundleManifest manifest) throws AutoUpgradeException {
		long declaredTotal = 0;
		for (ManifestEntry entry : manifest.entries) {
			EntrySource source = EntrySource.fromJson(entry.source).orElseThrow();
			String payload;
			long maxBytes;
			if (source == EntrySource.LOCAL) {
				payload = entry.blob;
				maxBytes = AutoUpgradeConstants.MAX_BLOB_BYTES;
			} else if (source == EntrySource.RAW) {
				payload = "raw/" + entry.path;
				maxBytes = AutoUpgradeConstants.MAX_RAW_FILE_BYTES;
			} else {
				continue;
			}
			ZipEntry zipEntry = zip.getEntry(payload);
			if (zipEntry == null || zipEntry.isDirectory()) {
				throw new AutoUpgradeException("bundle.error.missing_payload", payload);
			}
			if (zipEntry.getSize() >= 0) {
				if (entry.size != null && zipEntry.getSize() != entry.size) {
					throw new AutoUpgradeException("bundle.error.size_mismatch", entry.path);
				}
				if (zipEntry.getSize() > maxBytes) {
					throw new AutoUpgradeException("bundle.error.too_large", payload);
				}
				declaredTotal += zipEntry.getSize();
				if (declaredTotal > AutoUpgradeConstants.MAX_TOTAL_IMPORT_BYTES) {
					throw new AutoUpgradeException("bundle.error.too_large", "bundle exceeds total size limit");
				}
			}
		}
	}

	private final class Session {
		private final ZipFile zip;
		private final BundleManifest manifest;
		private final OperationReport report;
		private final AutoUpgradeConfig config;
		private final Path staging;
		private final BackupManager backup;
		private final List<TrackedEntry> newTracked = new ArrayList<>();
		private final List<PendingRestartItem> pending = new ArrayList<>();
		private final Set<String> pendingSeen = new HashSet<>();
		private final Map<String, PreparedRemote> preparedByProject = new LinkedHashMap<>();
		private final List<PreparedRemote> preparedOrder = new ArrayList<>();
		private final Map<String, String> oldVersionsByProject = new HashMap<>();
		private final Map<String, String> oldModVersionsByProject = new HashMap<>();
		private final Set<String> remoteDestinations = new HashSet<>();
		private final Set<String> remoteModIds = new HashSet<>();
		private final Set<String> localEnabledModIds = new HashSet<>();
		private final Set<String> localShaderNames = new LinkedHashSet<>();
		private final Set<String> rawResourcePackTopDirs = new LinkedHashSet<>();
		private final Set<String> reportedResourcePacks = new HashSet<>();
		private long stagingCounter;
		private long totalExtracted;
		private int rawRestored;
		private boolean rawResourcePackTouched;

		private Session(ZipFile zip, BundleManifest manifest, OperationReport report, AutoUpgradeConfig config, Path staging, Instant started) {
			this.zip = zip;
			this.manifest = manifest;
			this.report = report;
			this.config = config;
			this.staging = staging;
			this.backup = new BackupManager(context, config.backupOldFiles, "import", started);
		}

		private void run() {
			for (ManifestEntry entry : manifest.entries) {
				if (EntrySource.MODRINTH.jsonName().equals(entry.source) && entry.modrinth != null) {
					oldVersionsByProject.putIfAbsent(entry.modrinth.projectId, entry.modrinth.versionNumber);
					if (entry.modrinth.modVersion != null) {
						oldModVersionsByProject.putIfAbsent(entry.modrinth.projectId, entry.modrinth.modVersion);
					}
				}
			}
			collectLocalShaderNames();
			prepareRemotes();
			restoreRawFiles();
			if (rawResourcePackTouched) {
				analyzeRawResourcePackDirs();
			}
			processLocalBlobs();
			installPreparedRemotes();
			restoreOptionsFile();
			report.addNote("report.note.raw_restored", String.valueOf(rawRestored));
			if (backup.hasBackups()) {
				report.addNote("report.note.backup_location", context.gameDir().relativize(backup.backupRoot()).toString().replace('\\', '/'));
			}
		}

		private void collectLocalShaderNames() {
			for (ManifestEntry entry : manifest.entries) {
				BundleKind kind = BundleKind.fromManifestName(entry.kind).orElse(null);
				if (kind == BundleKind.SHADER && EntrySource.LOCAL.jsonName().equals(entry.source)) {
					localShaderNames.add(PathSafety.basename(entry.path));
					localShaderNames.add(entry.name);
				} else if (kind == BundleKind.SHADER && EntrySource.RAW.jsonName().equals(entry.source)) {
					String relative = entry.path.startsWith("shaderpacks/") ? entry.path.substring("shaderpacks/".length()) : entry.path;
					int slash = relative.indexOf('/');
					localShaderNames.add(slash >= 0 ? relative.substring(0, slash) : PathSafety.basename(relative));
				} else if (kind == BundleKind.RESOURCEPACK && EntrySource.RAW.jsonName().equals(entry.source) && entry.path.startsWith("resourcepacks/")) {
					String relative = entry.path.substring("resourcepacks/".length());
					int slash = relative.indexOf('/');
					if (slash > 0) {
						rawResourcePackTopDirs.add(relative.substring(0, slash));
					}
				}
			}
		}

		private record PreparedRemote(RemoteInstallPlanner.PlannedRemote item, Path staged, String destRel, Path destAbs, String modId, String modVersion) {
		}

		private void prepareRemotes() {
			for (ManifestEntry entry : manifest.entries) {
				if (!EntrySource.MODRINTH.jsonName().equals(entry.source) || entry.modrinth == null) {
					continue;
				}
				BundleKind kind = BundleKind.fromManifestName(entry.kind).orElse(null);
				if (kind == null || !kind.isContent()) {
					continue;
				}
				String displayName = entry.modrinth.name != null && !entry.modrinth.name.isBlank() ? entry.modrinth.name : entry.name;
				RemoteInstallPlanner planner = new RemoteInstallPlanner(api, context, config);
				RemoteInstallPlanner.PlanResult plan = planner.planProject(kind, entry.modrinth.projectId, null, displayName);
				report.notes.addAll(plan.notes);
				if (!plan.success) {
					report.noCompatible.addAll(plan.noCompatible);
					report.failed.addAll(plan.failed);
					continue;
				}
				List<PreparedRemote> rootPrepared = new ArrayList<>();
				boolean blocked = false;
				String failedProject = null;
				boolean rootSelf = false;
				for (RemoteInstallPlanner.PlannedRemote item : plan.planned) {
					if (preparedByProject.containsKey(item.projectId())) {
						continue;
					}
					Path staged = newStagingPath("remote");
					try {
						api.downloadFile(item.file(), staged);
						verifyDownloaded(staged, item.file());
					} catch (AutoUpgradeException e) {
						report.failed.add(ReportItem.update(item.displayName(), null, null, item.versionNumber(), "remote.reason.download_failed", safeNetworkDetail(e)).withVersion(item.versionNumber()));
						failedProject = item.projectId();
						blocked = true;
						break;
					} catch (RuntimeException e) {
						report.failed.add(ReportItem.update(item.displayName(), null, null, item.versionNumber(), "remote.reason.download_failed", IoUtils.safeDetail(e)).withVersion(item.versionNumber()));
						failedProject = item.projectId();
						blocked = true;
						break;
					}
					if (item.kind() == BundleKind.MOD && ModCompatibility.readModIdLenient(staged).map("autoupgrade"::equals).orElse(false)) {
						report.addNote("report.note.skipped_self_mod", item.displayName());
						try {
							Files.deleteIfExists(staged);
						} catch (IOException ignored) {
						}
						if (item.projectId().equals(plan.root.projectId())) {
							rootSelf = true;
						}
						continue;
					}
					String destRel;
					Path destAbs;
					try {
						destRel = item.kind().directory() + "/" + PathSafety.validateFileName(item.file().filename);
						destAbs = PathSafety.resolveUnder(context.gameDir(), destRel);
					} catch (AutoUpgradeException e) {
						report.failed.add(ReportItem.update(item.displayName(), null, null, item.versionNumber(), e.reasonKey(), e.detail()).withVersion(item.versionNumber()));
						failedProject = item.projectId();
						blocked = true;
						break;
					}
					if (item.kind() == BundleKind.RESOURCEPACK) {
						ResourcePackCompatibility.Result compat = ResourcePackCompatibility.inspect(staged, context);
						if (!compat.compatible()) {
							report.noCompatible.add(ReportItem.update(item.displayName(), destRel, null, item.versionNumber(), "remote.reason.pack_format_incompatible", compat.detail()).withVersion(item.versionNumber()));
							blocked = true;
							break;
						}
					}
					ModCompatibility.ModMetadata modMetadata = item.kind() == BundleKind.MOD ? ModCompatibility.readModMetadataLenient(staged).orElse(null) : null;
					String modId = modMetadata == null ? null : modMetadata.modId();
					String modVersion = modMetadata == null ? null : modMetadata.version();
					rootPrepared.add(new PreparedRemote(item, staged, destRel, destAbs, modId, modVersion));
				}
				if (rootSelf) {
					for (PreparedRemote prepared : rootPrepared) {
						try {
							Files.deleteIfExists(prepared.staged);
						} catch (IOException ignored) {
						}
					}
					continue;
				}
				if (blocked) {
					if (failedProject != null && !failedProject.equals(plan.root.projectId())) {
						report.failed.add(ReportItem.update(plan.root.displayName(), null, null, plan.root.versionNumber(), "remote.reason.required_dependency_failed", failedProject).withVersion(plan.root.versionNumber()));
					}
					for (PreparedRemote prepared : rootPrepared) {
						try {
							Files.deleteIfExists(prepared.staged);
						} catch (IOException ignored) {
						}
					}
					continue;
				}
				for (PreparedRemote prepared : rootPrepared) {
					preparedByProject.put(prepared.item.projectId(), prepared);
					preparedOrder.add(prepared);
					remoteDestinations.add(prepared.destRel);
					if (prepared.modId != null) {
						remoteModIds.add(prepared.modId);
					}
				}
			}
		}

		private void verifyDownloaded(Path staged, ModrinthModels.VersionFile file) throws AutoUpgradeException {
			HashUtils.Hashes actual;
			try {
				actual = HashUtils.hash(staged);
			} catch (IOException e) {
				throw new AutoUpgradeException("remote.reason.download_failed", file.filename);
			}
			if (file.size != null && file.size > 0 && actual.size() != file.size) {
				try {
					Files.deleteIfExists(staged);
				} catch (IOException ignored) {
				}
				throw new AutoUpgradeException("remote.reason.size_mismatch", file.filename);
			}
			if (!HashUtils.verifyHex(file.hashes.sha512, actual.sha512())) {
				try {
					Files.deleteIfExists(staged);
				} catch (IOException ignored) {
				}
				throw new AutoUpgradeException("remote.reason.hash_mismatch", file.filename + " SHA-512");
			}
			if (file.hashes.sha1 != null && !file.hashes.sha1.isBlank() && !HashUtils.verifyHex(file.hashes.sha1, actual.sha1())) {
				try {
					Files.deleteIfExists(staged);
				} catch (IOException ignored) {
				}
				throw new AutoUpgradeException("remote.reason.hash_mismatch", file.filename + " SHA-1");
			}
		}

		private void restoreRawFiles() {
			for (ManifestEntry entry : manifest.entries) {
				if (!EntrySource.RAW.jsonName().equals(entry.source)) {
					continue;
				}
				BundleKind kind = BundleKind.fromManifestName(entry.kind).orElse(null);
				if (kind == BundleKind.OPTIONS) {
					continue;
				}
				if ("config/autoupgrade.json".equals(entry.path)) {
					report.addNote("report.note.skipped_autoupgrade_config", entry.path);
					continue;
				}
				try {
					Path staged = newStagingPath("raw");
					extractAndVerify("raw/" + entry.path, entry.size, entry.sha512, entry.sha1, staged, AutoUpgradeConstants.MAX_RAW_FILE_BYTES);
					if ("config/iris.properties".equals(entry.path) || "config/oculus.properties".equals(entry.path)) {
						sanitizeShaderProperties(staged);
					}
					Path target = PathSafety.resolveUnder(context.gameDir(), entry.path);
					moveIntoPlace(staged, target, entry.path);
					rawRestored++;
					if (entry.path.startsWith("resourcepacks/")) {
						rawResourcePackTouched = true;
					}
				} catch (AutoUpgradeException e) {
					report.failed.add(ReportItem.of(entry.name, entry.path, e.reasonKey(), e.detail()));
				}
			}
		}

		private void sanitizeShaderProperties(Path staged) throws AutoUpgradeException {
			try {
				if (Files.size(staged) > MAX_TRANSFORM_FILE_BYTES) {
					throw new AutoUpgradeException("bundle.error.too_large", "shader properties file is too large");
				}
				String content = Files.readString(staged, StandardCharsets.UTF_8);
				ShaderConfigSanitizer.Result sanitized = ShaderConfigSanitizer.sanitize(content, localShaderNames);
				if (!sanitized.clearedKeys().isEmpty()) {
					Files.writeString(staged, sanitized.content(), StandardCharsets.UTF_8);
					report.addNote("report.note.shader_selection_cleared", String.join(", ", sanitized.clearedKeys()));
				}
			} catch (IOException e) {
				throw new AutoUpgradeException("bundle.error.io", "cannot sanitize shader properties");
			}
		}

		private void analyzeRawResourcePackDirs() {
			for (String name : rawResourcePackTopDirs) {
				Path child = context.gameDir().resolve("resourcepacks").resolve(name);
				String path = "resourcepacks/" + name;
				if (reportedResourcePacks.contains(path) || !Files.isDirectory(child, java.nio.file.LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(child)) {
					continue;
				}
				ResourcePackCompatibility.Result compat = ResourcePackCompatibility.inspect(child, context);
				if (compat.compatible()) {
					reportedResourcePacks.add(path);
					report.installed.add(ReportItem.of(path, path, "local.reason.resourcepack_compatible", compat.detail()));
				} else {
					reportedResourcePacks.add(path);
					report.localIncompatible.add(ReportItem.of(path, path, "local.reason.resourcepack_incompatible", compat.detail()));
				}
			}
		}

		private void processLocalBlobs() {
			for (ManifestEntry entry : manifest.entries) {
				if (!EntrySource.LOCAL.jsonName().equals(entry.source)) {
					continue;
				}
				BundleKind kind = BundleKind.fromManifestName(entry.kind).orElse(null);
				if (kind == null || !kind.isContent()) {
					continue;
				}
				Path staged = newStagingPath("local");
				try {
					extractAndVerify(entry.blob, entry.size, entry.sha512, entry.sha1, staged, AutoUpgradeConstants.MAX_BLOB_BYTES);
				} catch (AutoUpgradeException e) {
					report.failed.add(ReportItem.of(entry.name, entry.path, e.reasonKey(), e.detail()));
					continue;
				}
				switch (kind) {
					case MOD -> handleLocalMod(entry, staged);
					case RESOURCEPACK -> handleLocalResourcePack(entry, staged);
					case SHADER -> handleLocalShader(entry, staged);
					default -> {
					}
				}
			}
		}

		private void handleLocalMod(ManifestEntry entry, Path staged) {
			ModCompatibility.Result result = ModCompatibility.inspectJar(staged, context);
			String modId = result.modId() != null ? result.modId() : ModCompatibility.readModIdLenient(staged).orElse(null);
			if ("autoupgrade".equals(modId)) {
				report.addNote("report.note.skipped_self_mod", entry.name);
				return;
			}
			String destRel = entry.path;
			String reasonKey = null;
			String detail = null;
			if (!result.compatible()) {
				reasonKey = result.reasonKey() != null ? result.reasonKey() : "local.reason.metadata_corrupt";
				detail = result.detail();
			} else if (modId != null && remoteModIds.contains(modId)) {
				reasonKey = "local.reason.conflict_remote";
				detail = modId;
			} else if (modId != null && localEnabledModIds.contains(modId)) {
				reasonKey = "local.reason.conflict_local";
				detail = modId;
			} else if (remoteDestinations.contains(destRel)) {
				reasonKey = "local.reason.conflict_remote";
				detail = destRel;
			}
			if (reasonKey != null) {
				String disabledRel = PathSafety.disabledModPath(destRel);
				try {
					Path disabledTarget = PathSafety.resolveUnder(context.gameDir(), disabledRel);
					moveIntoPlace(staged, disabledTarget, disabledRel);
					Path original = PathSafety.resolveUnder(context.gameDir(), destRel);
					if (!original.equals(disabledTarget) && Files.isRegularFile(original)) {
						backup.backupExisting(original);
						Files.deleteIfExists(original);
					}
					report.localIncompatible.add(ReportItem.update(entry.name, disabledRel, null, null, reasonKey, detail));
				} catch (AutoUpgradeException e) {
					report.failed.add(ReportItem.of(entry.name, entry.path, e.reasonKey(), e.detail()));
				} catch (IOException e) {
					report.failed.add(ReportItem.of(entry.name, entry.path, "bundle.error.write_failed", IoUtils.safeDetail(e)));
				}
				return;
			}
			try {
				Path target = PathSafety.resolveUnder(context.gameDir(), destRel);
				moveIntoPlace(staged, target, destRel);
				if (modId != null) {
					localEnabledModIds.add(modId);
				}
				report.installed.add(ReportItem.update(entry.name, destRel, null, result.version(), "local.reason.mod_compatible", modId != null ? modId : entry.name).withVersion(result.version()));
				addPending(entry.name, destRel, result.version(), BundleKind.MOD.manifestName(), "restart.reason.local_mod_installed");
				report.restartRequired.add(ReportItem.update(entry.name, destRel, null, result.version(), "restart.reason.local_mod_installed", null).withVersion(result.version()));
			} catch (AutoUpgradeException e) {
				report.failed.add(ReportItem.of(entry.name, entry.path, e.reasonKey(), e.detail()));
			}
		}

		private void handleLocalResourcePack(ManifestEntry entry, Path staged) {
			if (remoteDestinations.contains(entry.path)) {
				report.localIncompatible.add(ReportItem.of(entry.name, entry.path, "local.reason.conflict_remote", entry.path));
				return;
			}
			ResourcePackCompatibility.Result compat = ResourcePackCompatibility.inspect(staged, context);
			try {
				Path target = PathSafety.resolveUnder(context.gameDir(), entry.path);
				moveIntoPlace(staged, target, entry.path);
			} catch (AutoUpgradeException e) {
				report.failed.add(ReportItem.of(entry.name, entry.path, e.reasonKey(), e.detail()));
				return;
			}
			reportedResourcePacks.add(entry.path);
			if (compat.compatible()) {
				report.installed.add(ReportItem.of(entry.name, entry.path, "local.reason.resourcepack_compatible", compat.detail()));
			} else {
				report.localIncompatible.add(ReportItem.of(entry.name, entry.path, "local.reason.resourcepack_incompatible", compat.detail()));
			}
		}

		private void handleLocalShader(ManifestEntry entry, Path staged) {
			if (remoteDestinations.contains(entry.path)) {
				report.localIncompatible.add(ReportItem.of(entry.name, entry.path, "local.reason.conflict_remote", entry.path));
				return;
			}
			try {
				Path target = PathSafety.resolveUnder(context.gameDir(), entry.path);
				moveIntoPlace(staged, target, entry.path);
			} catch (AutoUpgradeException e) {
				report.failed.add(ReportItem.of(entry.name, entry.path, e.reasonKey(), e.detail()));
				return;
			}
			report.localIncompatible.add(ReportItem.of(entry.name, entry.path, "local.reason.shader_unverifiable", entry.name));
		}

		private void installPreparedRemotes() {
			for (PreparedRemote prepared : preparedOrder) {
				RemoteInstallPlanner.PlannedRemote item = prepared.item;
				try {
					moveIntoPlace(prepared.staged, prepared.destAbs, prepared.destRel);
				} catch (AutoUpgradeException e) {
					report.failed.add(ReportItem.update(item.displayName(), prepared.destRel, null, item.versionNumber(), e.reasonKey(), e.detail()).withVersion(item.versionNumber()));
					continue;
				}
				String oldVersion = oldVersionsByProject.get(item.projectId());
				boolean hadOld = oldVersion != null && !oldVersion.isBlank();
				String reasonKey = hadOld ? "remote.reason.updated" : "remote.reason.installed";
				ReportItem installedItem = ReportItem.update(item.displayName(), prepared.destRel, hadOld ? oldVersion : null, item.versionNumber(), reasonKey, item.kind().manifestName()).withVersion(item.versionNumber());
				installedItem.oldModVersion = oldModVersionsByProject.get(item.projectId());
				installedItem.modVersion = prepared.modVersion();
				report.updated.add(installedItem);

				TrackedEntry tracked = new TrackedEntry();
				tracked.projectId = item.projectId();
				tracked.versionId = item.version().id;
				tracked.versionNumber = item.versionNumber();
				tracked.modVersion = prepared.modVersion();
				tracked.datePublished = item.version().datePublished;
				tracked.kind = item.kind().manifestName();
				tracked.path = prepared.destRel;
				tracked.filename = PathSafety.basename(prepared.destRel);
				tracked.name = item.displayName();
				tracked.versionType = item.version().versionType;
				tracked.sourceBundle = manifest.bundleId;
				newTracked.add(tracked);

				addPending(item.displayName(), prepared.destRel, item.versionNumber(), item.kind().manifestName(), "restart.reason.content_installed");
				report.restartRequired.add(ReportItem.update(item.displayName(), prepared.destRel, null, item.versionNumber(), "restart.reason.content_installed", null).withVersion(item.versionNumber()));
			}
		}

		private void restoreOptionsFile() {
			ManifestEntry optionsEntry = null;
			for (ManifestEntry entry : manifest.entries) {
				if (EntrySource.RAW.jsonName().equals(entry.source) && "options".equals(entry.kind)) {
					optionsEntry = entry;
					break;
				}
			}
			if (optionsEntry == null) {
				return;
			}
			Path staged = newStagingPath("options");
			try {
				extractAndVerify("raw/options.txt", optionsEntry.size, optionsEntry.sha512, optionsEntry.sha1, staged, MAX_TRANSFORM_FILE_BYTES);
				String content = Files.readString(staged, StandardCharsets.UTF_8);
				OptionsTxt.FilterResult filtered = OptionsTxt.filterResourcePacks(content, this::keepEnabledResourcePack);
				if (filtered.malformed()) {
					report.addNote("report.note.options_malformed", "resourcePacks");
				}
				if (!filtered.removed().isEmpty()) {
					String joined = String.join(", ", filtered.removed());
					if (joined.length() > 300) {
						joined = joined.substring(0, 300) + "...";
					}
					report.addNote("report.note.options_filtered_packs", joined);
				}
				Files.writeString(staged, filtered.content(), StandardCharsets.UTF_8);
				Path target = PathSafety.resolveUnder(context.gameDir(), "options.txt");
				moveIntoPlace(staged, target, "options.txt");
				addPending("options.txt", "options.txt", null, BundleKind.OPTIONS.manifestName(), "restart.reason.options_restored");
				report.restartRequired.add(ReportItem.of("options.txt", "options.txt", "restart.reason.options_restored", null));
			} catch (AutoUpgradeException e) {
				report.failed.add(ReportItem.of(optionsEntry.name, "options.txt", e.reasonKey(), e.detail()));
			} catch (IOException e) {
				report.failed.add(ReportItem.of(optionsEntry.name, "options.txt", "bundle.error.write_failed", IoUtils.safeDetail(e)));
			}
		}

		private boolean keepEnabledResourcePack(String packId) {
			String name = OptionsTxt.resourcePackFileName(packId);
			if (name == null) {
				return true;
			}
			try {
				Path pack = PathSafety.resolveUnder(context.gameDir(), "resourcepacks/" + name);
				if (!Files.exists(pack)) {
					return false;
				}
				return ResourcePackCompatibility.inspect(pack, context).compatible();
			} catch (AutoUpgradeException e) {
				return false;
			}
		}

		private void addPending(String name, String path, String version, String kind, String reasonKey) {
			String key = path + "|" + kind;
			if (pendingSeen.add(key)) {
				pending.add(new PendingRestartItem(name, path, version, kind, reasonKey));
			}
		}

		private void moveIntoPlace(Path staged, Path target, String displayPath) throws AutoUpgradeException {
			try {
				if (Files.exists(target) && !Files.isRegularFile(target)) {
					throw new AutoUpgradeException("bundle.error.target_is_directory", displayPath);
				}
				backup.backupExisting(target);
				IoUtils.atomicMove(staged, target);
			} catch (IOException e) {
				throw new AutoUpgradeException("bundle.error.write_failed", displayPath + " (" + e.getClass().getSimpleName() + ")");
			}
		}

		private Path newStagingPath(String prefix) {
			stagingCounter++;
			return staging.resolve(prefix + "-" + stagingCounter + ".tmp");
		}

		private void extractAndVerify(String payloadPath, Long expectedSize, String expectedSha512, String expectedSha1, Path destination, long maxBytes) throws AutoUpgradeException {
			ZipEntry zipEntry = zip.getEntry(payloadPath);
			if (zipEntry == null || zipEntry.isDirectory()) {
				throw new AutoUpgradeException("bundle.error.missing_payload", payloadPath);
			}
			if (zipEntry.getSize() > maxBytes) {
				throw new AutoUpgradeException("bundle.error.too_large", payloadPath);
			}
			long actualSize = 0;
			byte[] buffer = new byte[65536];
			try (InputStream in = zip.getInputStream(zipEntry); var out = Files.newOutputStream(destination)) {
				int read;
				while ((read = in.read(buffer)) != -1) {
					actualSize += read;
					totalExtracted += read;
					if (actualSize > maxBytes || totalExtracted > AutoUpgradeConstants.MAX_TOTAL_IMPORT_BYTES) {
						throw new AutoUpgradeException("bundle.error.too_large", payloadPath);
					}
					out.write(buffer, 0, read);
				}
			} catch (IOException e) {
				throw new AutoUpgradeException("bundle.error.corrupt_entry", payloadPath);
			}
			if (expectedSize != null && actualSize != expectedSize) {
				throw new AutoUpgradeException("bundle.error.size_mismatch", payloadPath);
			}
			HashUtils.Hashes actual;
			try {
				actual = HashUtils.hash(destination);
			} catch (IOException e) {
				throw new AutoUpgradeException("bundle.error.io", "cannot hash staged payload");
			}
			if (expectedSha512 != null && !HashUtils.verifyHex(expectedSha512, actual.sha512())) {
				throw new AutoUpgradeException("bundle.reason.hash_mismatch", payloadPath + " SHA-512");
			}
			if (expectedSha1 != null && !HashUtils.verifyHex(expectedSha1, actual.sha1())) {
				throw new AutoUpgradeException("bundle.reason.hash_mismatch", payloadPath + " SHA-1");
			}
		}
	}

	private static String safeNetworkDetail(AutoUpgradeException e) {
		if (e.detail() != null && !e.detail().isBlank()) {
			return e.detail();
		}
		return e.reasonKey();
	}

	private static String resourcePathLabel(BundleKind kind, ManifestEntry entry) {
		return kind.directory() + "/" + entry.name;
	}
}
