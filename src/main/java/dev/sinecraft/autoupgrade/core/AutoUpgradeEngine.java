package dev.sinecraft.autoupgrade.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class AutoUpgradeEngine {
	private static final Logger LOGGER = Logger.getLogger("autoupgrade");

	private final GameContext context;
	private final ModrinthApi api;
	private final Clock clock;

	public AutoUpgradeEngine(GameContext context, ModrinthApi api, Clock clock) {
		this.context = context;
		this.api = api;
		this.clock = clock;
	}

	public GameContext context() {
		return context;
	}

	public synchronized StateData loadState() {
		return StateStore.load(context, clock.instant());
	}

	public synchronized int acknowledgeStartup() {
		StateData state = loadState();
		int cleared = state.pendingRestart.size();
		if (cleared > 0) {
			state.pendingRestart.clear();
			saveState(state);
		}
		return cleared;
	}

	public synchronized BundleExporter.ExportOutcome exportBundle(AutoUpgradeConfig config) throws AutoUpgradeException {
		Instant now = clock.instant();
		Path output = nextBundlePath(now);
		try {
			BundleExporter.ExportOutcome outcome = new BundleExporter(context, api, clock).exportBundle(output, config);
			StateData state = loadState();
			state.lastReport = outcome.report();
			saveState(state);
			return outcome;
		} catch (AutoUpgradeException e) {
			recordFailureReport("export", output.getFileName().toString(), e, now);
			throw e;
		}
	}

	private Path nextBundlePath(Instant now) {
		String base = "autoupgrade-bundle-" + IoUtils.fileTimestamp(now);
		Path candidate = context.bundlesDir().resolve(base + ".zip");
		int suffix = 2;
		while (Files.exists(candidate)) {
			candidate = context.bundlesDir().resolve(base + "-" + suffix + ".zip");
			suffix++;
		}
		return candidate;
	}

	public synchronized OperationReport importBundle(Path bundleZip, AutoUpgradeConfig config) throws AutoUpgradeException {
		Instant now = clock.instant();
		String bundleName = bundleZip == null || bundleZip.getFileName() == null ? "bundle.zip" : bundleZip.getFileName().toString();
		try {
			BundleImporter.ImportOutcome outcome = new BundleImporter(context, api, clock).importBundle(bundleZip, config);
			StateData state = loadState();
			removeOldTrackedFiles(state, outcome.tracked(), config, outcome.report());
			for (TrackedEntry tracked : outcome.tracked()) {
				upsertTracked(state, tracked);
			}
			for (PendingRestartItem item : outcome.pendingRestart()) {
				mergePending(state, item);
			}
			state.lastReport = outcome.report();
			saveState(state);
			return outcome.report();
		} catch (AutoUpgradeException e) {
			recordFailureReport("bundle_import", bundleName, e, now);
			throw e;
		}
	}

	public synchronized AutoModpackSyncClient.SyncOffer checkServerSync(AutoUpgradeConfig config) throws AutoUpgradeException {
		return new AutoModpackSyncClient(context, clock).check(config.serverSyncUrl, AutoModpackSyncClient.resolveBearerToken());
	}

	public synchronized OperationReport applyServerSync(AutoModpackSyncClient.SyncOffer offer, AutoUpgradeConfig config) throws AutoUpgradeException {
		Instant now = clock.instant();
		String label = offer == null || offer.modpackName == null || offer.modpackName.isBlank()
			? (offer == null ? "server-sync" : offer.baseUrl)
			: offer.modpackName;
		try {
			OperationReport report = new AutoModpackSyncClient(context, clock).apply(offer, config, AutoModpackSyncClient.resolveBearerToken());
			StateData state = loadState();
			for (ReportItem item : report.restartRequired) {
				mergePending(state, new PendingRestartItem(item.name, item.path, null, "mod", item.reasonKey));
			}
			state.lastReport = report;
			saveState(state);
			return report;
		} catch (AutoUpgradeException e) {
			recordFailureReport("server_sync", label, e, now);
			throw e;
		}
	}

	private void removeOldTrackedFiles(StateData state, List<TrackedEntry> incoming, AutoUpgradeConfig config, OperationReport report) {
		BackupManager backup = new BackupManager(context, config.backupOldFiles, "import", clock.instant());
		for (TrackedEntry tracked : incoming) {
			TrackedEntry previous = findTracked(state, tracked.projectId);
			if (previous == null || previous.path == null || previous.path.equals(tracked.path)) {
				continue;
			}
			if (!previous.isContentKind() || !tracked.isContentKind()) {
				continue;
			}
			if (isPathShared(state, incoming, tracked.projectId, previous.path)) {
				continue;
			}
			try {
				Path oldPath = PathSafety.resolveUnder(context.gameDir(), previous.path);
				if (Files.isRegularFile(oldPath)) {
					backup.backupExisting(oldPath);
					Files.deleteIfExists(oldPath);
					report.notes.add(ReportItem.of("", previous.path, "report.note.removed_old_tracked", previous.path));
				}
			} catch (AutoUpgradeException | IOException e) {
				LOGGER.log(Level.WARNING, "Could not remove a replaced tracked file ({0})", e.getClass().getSimpleName());
			}
		}
	}

	private static boolean isPathShared(StateData state, List<TrackedEntry> incoming, String ownProjectId, String path) {
		for (TrackedEntry candidate : state.tracked) {
			if (!ownProjectId.equals(candidate.projectId) && path.equals(candidate.path)) {
				return true;
			}
		}
		for (TrackedEntry candidate : incoming) {
			if (!ownProjectId.equals(candidate.projectId) && path.equals(candidate.path)) {
				return true;
			}
		}
		return false;
	}

	private void recordFailureReport(String operation, String targetName, AutoUpgradeException error, Instant started) {
		StateData state = loadState();
		OperationReport report = OperationReport.create(operation, started);
		report.bundleName = targetName;
		report.failed.add(ReportItem.of(targetName, null, error.reasonKey(), error.detail()));
		report.finish(clock.instant());
		state.lastReport = report;
		saveState(state);
	}

	public synchronized OperationReport checkForUpdates(AutoUpgradeConfig config, boolean startup, boolean forceDownload) {
		Instant started = clock.instant();
		String operation = forceDownload ? "update_manual" : startup ? "update_check_startup" : "update_check_manual";
		OperationReport report = OperationReport.create(operation, started);
		StateData state = loadState();
		boolean download = forceDownload || config.autoDownload;
		Path stagingRoot = context.stagingDir().resolve("update-" + IoUtils.fileTimestamp(started) + "-" + UUID.randomUUID().toString().substring(0, 8));
		int skippedBySettings = 0;
		try {
			if (state.tracked.isEmpty()) {
				report.addNote("report.note.no_tracked_entries", "0");
				state.lastCheckAt = clock.instant().toString();
				report.finish(clock.instant());
				state.lastReport = report;
				saveState(state);
				return report;
			}
			List<TrackedEntry> snapshot = new ArrayList<>();
			for (TrackedEntry entry : state.tracked) {
				snapshot.add(entry.copy());
			}
			Set<String> providedProjects = new HashSet<>();
			for (TrackedEntry entry : snapshot) {
				if (entry.projectId == null || entry.path == null) {
					continue;
				}
				try {
					if (Files.isRegularFile(PathSafety.resolveUnder(context.gameDir(), entry.path))) {
						providedProjects.add(entry.projectId);
					}
				} catch (AutoUpgradeException ignored) {
				}
			}
			int rootIndex = 0;
			Set<String> updatedThisRun = new HashSet<>();
			for (TrackedEntry entry : snapshot) {
				if (updatedThisRun.contains(entry.projectId)) {
					continue;
				}
				BundleKind kind = BundleKind.fromManifestName(entry.kind).orElse(null);
				if (kind == null || !kind.isContent()) {
					report.failed.add(ReportItem.update(entry.name != null ? entry.name : String.valueOf(entry.projectId), entry.path, entry.versionNumber, null, "remote.reason.invalid_state", entry.kind));
					continue;
				}
				if ((kind == BundleKind.RESOURCEPACK || kind == BundleKind.SHADER) && !config.includeResourcePacksAndShaders) {
					skippedBySettings++;
					continue;
				}
				List<ModrinthModels.VersionInfo> versions;
				try {
					versions = api.getProjectVersions(entry.projectId);
				} catch (AutoUpgradeException e) {
					report.failed.add(ReportItem.update(displayName(entry), entry.path, entry.versionNumber, null, "remote.reason.check_failed", safeDetail(e)));
					continue;
				} catch (RuntimeException e) {
					report.failed.add(ReportItem.update(displayName(entry), entry.path, entry.versionNumber, null, "remote.reason.check_failed", IoUtils.safeDetail(e)));
					continue;
				}
				Optional<ModrinthModels.VersionInfo> best = VersionResolver.selectBest(versions, kind, context, config);
				if (best.isEmpty()) {
					report.noCompatible.add(ReportItem.update(displayName(entry), entry.path, entry.versionNumber, null, "remote.reason.no_compatible_version", kind.manifestName() + " / " + context.minecraftVersion()).withVersion(entry.versionNumber));
					continue;
				}
				ModrinthModels.VersionInfo candidate = best.get();
				Path installedPath;
				try {
					installedPath = PathSafety.resolveUnder(context.gameDir(), entry.path);
				} catch (AutoUpgradeException e) {
					report.failed.add(ReportItem.update(displayName(entry), entry.path, entry.versionNumber, candidate.versionNumber, "remote.reason.invalid_state", e.detail()));
					continue;
				}
				boolean fileMissing = !Files.isRegularFile(installedPath);
				if (!fileMissing && !VersionResolver.isUpdateAvailable(candidate, entry)) {
					report.upToDate.add(ReportItem.update(displayName(entry), entry.path, entry.versionNumber, entry.versionNumber, "remote.reason.up_to_date", kind.manifestName()).withVersion(entry.versionNumber));
					continue;
				}
				if (!download) {
					report.available.add(ReportItem.update(displayName(entry), entry.path, entry.versionNumber, candidate.versionNumber, "remote.reason.update_available", kind.manifestName()).withVersion(candidate.versionNumber));
					continue;
				}
				rootIndex++;
				processUpdateRoot(config, state, report, entry, kind, candidate, fileMissing, stagingRoot.resolve("root-" + rootIndex), updatedThisRun, providedProjects);
			}
			if (skippedBySettings > 0) {
				report.addNote("report.note.resourcepack_updates_disabled", String.valueOf(skippedBySettings));
			}
			state.lastCheckAt = clock.instant().toString();
			report.finish(clock.instant());
			if (!report.failed.isEmpty() && !report.updated.isEmpty()) {
				report.status = OperationReport.STATUS_PARTIAL;
			}
			state.lastReport = report;
			saveState(state);
			return report;
		} finally {
			IoUtils.deleteRecursively(stagingRoot);
		}
	}

	private void processUpdateRoot(AutoUpgradeConfig config, StateData state, OperationReport report, TrackedEntry rootEntry, BundleKind rootKind, ModrinthModels.VersionInfo candidate, boolean fileMissing, Path staging, Set<String> updatedThisRun, Set<String> providedProjects) {
		RemoteInstallPlanner planner = new RemoteInstallPlanner(api, context, config, providedProjects);
		RemoteInstallPlanner.PlanResult plan = planner.planExact(rootKind, candidate, displayName(rootEntry));
		report.notes.addAll(plan.notes);
		if (!plan.success) {
			report.noCompatible.addAll(plan.noCompatible);
			report.failed.addAll(plan.failed);
			report.dependencySkipped.addAll(plan.dependencySkipped);
			return;
		}
		List<PendingItem> pendingItems = new ArrayList<>();
		boolean blocked = false;
		String failedProject = null;
		String noCompatibleRoot = null;
		try {
			Files.createDirectories(staging);
		} catch (IOException e) {
			report.failed.add(ReportItem.update(displayName(rootEntry), rootEntry.path, rootEntry.versionNumber, candidate.versionNumber, "bundle.error.write_failed", IoUtils.safeDetail(e)));
			return;
		}
		int index = 0;
		RemoteInstallPlanner.PlanResult currentPlan = plan;
		List<RemoteInstallPlanner.PlannedRemote> work = new ArrayList<>(plan.planned);
		Set<String> queued = new HashSet<>();
		for (RemoteInstallPlanner.PlannedRemote planned : work) {
			queued.add(planned.projectId());
		}
		for (int workIndex = 0; workIndex < work.size(); workIndex++) {
			RemoteInstallPlanner.PlannedRemote item = work.get(workIndex);
			boolean isRoot = item.projectId().equals(rootEntry.projectId);
			TrackedEntry existingDependency = isRoot ? null : findTracked(state, item.projectId());
			if (existingDependency != null && sameVersion(item.version(), existingDependency)) {
				try {
					Path depPath = PathSafety.resolveUnder(context.gameDir(), existingDependency.path);
					if (Files.isRegularFile(depPath)) {
						continue;
					}
				} catch (AutoUpgradeException ignored) {
				}
			}
			String destRel;
			Path destAbs;
			try {
				if (isRoot) {
					destRel = PathSafety.validateRelativePath(rootEntry.path);
				} else if (existingDependency != null && existingDependency.path != null) {
					destRel = PathSafety.validateRelativePath(existingDependency.path);
				} else {
					destRel = item.kind().directory() + "/" + PathSafety.validateFileName(item.file().filename);
				}
				if (!PathSafety.isRestorableContentPath(item.kind(), destRel)) {
					throw new AutoUpgradeException("bundle.error.unsafe_path", destRel);
				}
				destAbs = PathSafety.resolveUnder(context.gameDir(), destRel);
			} catch (AutoUpgradeException e) {
				report.failed.add(ReportItem.update(item.displayName(), isRoot ? rootEntry.path : null, null, item.versionNumber(), "remote.reason.invalid_state", e.detail()).withVersion(item.versionNumber()));
				failedProject = item.projectId();
				blocked = true;
				break;
			}
			index++;
			Path staged = staging.resolve("item-" + index + ".tmp");
			try {
				api.downloadFile(item.file(), staged);
				verifyDownloaded(staged, item.file());
			} catch (AutoUpgradeException e) {
				deleteStagedFile(staged);
				report.failed.add(ReportItem.update(item.displayName(), destRel, null, item.versionNumber(), "remote.reason.download_failed", safeDetail(e)).withVersion(item.versionNumber()));
				failedProject = item.projectId();
				blocked = true;
				break;
			} catch (RuntimeException e) {
				deleteStagedFile(staged);
				report.failed.add(ReportItem.update(item.displayName(), destRel, null, item.versionNumber(), "remote.reason.download_failed", IoUtils.safeDetail(e)).withVersion(item.versionNumber()));
				failedProject = item.projectId();
				blocked = true;
				break;
			}
			if (item.kind() == BundleKind.MOD && (item.source() == EntrySource.GITHUB || item.source() == EntrySource.CURSEFORGE)) {
				Optional<ModCompatibility.Result> explicit = ModCompatibility.explicitRemoteIncompatibility(staged, context);
				if (explicit.isPresent()) {
					deleteStagedFile(staged);
					ModCompatibility.Result incompatibility = explicit.get();
					report.noCompatible.add(ReportItem.update(item.displayName(), destRel, null, item.versionNumber(), incompatibility.reasonKey(), incompatibility.detail()).withVersion(item.versionNumber()));
					if (isRoot) {
						noCompatibleRoot = item.projectId();
					} else {
						failedProject = item.projectId();
					}
					blocked = true;
					break;
				}
			}
			if (item.kind() == BundleKind.RESOURCEPACK) {
				ResourcePackCompatibility.Result compat = ResourcePackCompatibility.inspect(staged, context);
				if (!compat.compatible()) {
					deleteStagedFile(staged);
					report.noCompatible.add(ReportItem.update(item.displayName(), destRel, null, item.versionNumber(), "remote.reason.pack_format_incompatible", compat.detail()).withVersion(item.versionNumber()));
					if (isRoot) {
						noCompatibleRoot = item.projectId();
					} else {
						failedProject = item.projectId();
					}
					blocked = true;
					break;
				}
			}
			if (item.kind() == BundleKind.MOD && ModCompatibility.readModIdLenient(staged).map("autoupgrade"::equals).orElse(false)) {
				report.addNote("report.note.skipped_self_mod", item.displayName());
				deleteStagedFile(staged);
				if (isRoot) {
					noCompatibleRoot = item.projectId();
					blocked = true;
					break;
				}
				continue;
			}
			if (isRoot && item.source() == EntrySource.GITHUB && item.kind() == BundleKind.MOD) {
				RemoteInstallPlanner.PlanResult expanded = planner.expandGithubDependencies(currentPlan, staged);
				report.notes.addAll(expanded.notes);
				if (!expanded.success) {
					deleteStagedFile(staged);
					report.noCompatible.addAll(expanded.noCompatible);
					report.failed.addAll(expanded.failed);
					report.dependencySkipped.addAll(expanded.dependencySkipped);
					if (expanded.dependencySkipped.isEmpty()) {
						if (!expanded.failed.isEmpty()) {
							report.failed.add(ReportItem.update(displayName(rootEntry), rootEntry.path, rootEntry.versionNumber, candidate.versionNumber, "remote.reason.required_dependency_failed", rootEntry.projectId).withVersion(candidate.versionNumber));
						} else {
							report.noCompatible.add(ReportItem.update(displayName(rootEntry), rootEntry.path, rootEntry.versionNumber, candidate.versionNumber, "remote.reason.required_dependency_unavailable", rootEntry.projectId).withVersion(candidate.versionNumber));
						}
					}
					blocked = true;
					failedProject = null;
					break;
				}
				currentPlan = expanded;
				for (RemoteInstallPlanner.PlannedRemote planned : expanded.planned) {
					if (queued.add(planned.projectId())) {
						work.add(planned);
					}
				}
			}
			pendingItems.add(new PendingItem(item, staged, destRel, destAbs, isRoot));
		}
		if (blocked) {
			deleteStaged(pendingItems);
			if (failedProject != null && !failedProject.equals(rootEntry.projectId)) {
				report.failed.add(ReportItem.update(displayName(rootEntry), rootEntry.path, rootEntry.versionNumber, candidate.versionNumber, "remote.reason.required_dependency_failed", failedProject).withVersion(candidate.versionNumber));
			}
			if (noCompatibleRoot != null) {
				// The pack compatibility entry above already explains the skip.
			}
			return;
		}

		boolean dependencyFailed = false;
		PendingItem rootItem = null;
		String rootDisplayName = candidate.name != null && !candidate.name.isBlank() ? candidate.name : displayName(rootEntry);
		for (PendingItem pendingItem : pendingItems) {
			if (pendingItem.isRoot) {
				rootItem = pendingItem;
				continue;
			}
			if (installOne(config, state, report, pendingItem, rootEntry, false, rootDisplayName)) {
				updatedThisRun.add(pendingItem.item.projectId());
			} else {
				dependencyFailed = true;
			}
		}
		if (dependencyFailed) {
			report.failed.add(ReportItem.update(displayName(rootEntry), rootEntry.path, rootEntry.versionNumber, candidate.versionNumber, "remote.reason.required_dependency_failed", "install failed").withVersion(candidate.versionNumber));
			if (rootItem != null) {
				deleteStaged(List.of(rootItem));
			}
			return;
		}
		if (rootItem != null && installOne(config, state, report, rootItem, rootEntry, fileMissing, rootDisplayName)) {
			updatedThisRun.add(rootItem.item.projectId());
		}
	}

	private record PendingItem(RemoteInstallPlanner.PlannedRemote item, Path staged, String destRel, Path destAbs, boolean isRoot) {
	}

	private boolean installOne(AutoUpgradeConfig config, StateData state, OperationReport report, PendingItem pendingItem, TrackedEntry rootEntry, boolean fileMissing, String rootDisplayName) {
		RemoteInstallPlanner.PlannedRemote item = pendingItem.item;
		String modVersion = null;
		if (item.kind() == BundleKind.MOD) {
			modVersion = ModCompatibility.readModMetadataLenient(pendingItem.staged).map(ModCompatibility.ModMetadata::version).orElse(null);
		}
		try {
			if (Files.exists(pendingItem.destAbs) && !Files.isRegularFile(pendingItem.destAbs)) {
				throw new AutoUpgradeException("bundle.error.target_is_directory", pendingItem.destRel);
			}
			BackupManager backup = new BackupManager(context, config.backupOldFiles, "update", clock.instant());
			backup.backupExisting(pendingItem.destAbs);
			IoUtils.atomicMove(pendingItem.staged, pendingItem.destAbs);
		} catch (AutoUpgradeException e) {
			report.failed.add(ReportItem.update(item.displayName(), pendingItem.destRel, null, item.versionNumber(), e.reasonKey(), e.detail()).withVersion(item.versionNumber()));
			return false;
		} catch (IOException e) {
			report.failed.add(ReportItem.update(item.displayName(), pendingItem.destRel, null, item.versionNumber(), "bundle.error.write_failed", pendingItem.destRel + " (" + e.getClass().getSimpleName() + ")").withVersion(item.versionNumber()));
			return false;
		}
		TrackedEntry existing = pendingItem.isRoot && rootEntry != null ? rootEntry : findTracked(state, item.projectId());
		String oldVersion = existing == null ? null : existing.versionNumber;
		String oldModVersion = existing == null ? null : existing.modVersion;
		String reasonKey;
		if (pendingItem.isRoot) {
			reasonKey = fileMissing ? "remote.reason.reinstalled_missing" : "remote.reason.updated";
		} else {
			reasonKey = existing == null ? "remote.reason.dependency_installed" : "remote.reason.dependency_updated";
		}
		TrackedEntry tracked = existing == null ? new TrackedEntry() : existing.copy();
		tracked.projectId = item.projectId();
		tracked.versionId = item.version().id;
		tracked.versionNumber = item.versionNumber();
		tracked.modVersion = modVersion;
		tracked.datePublished = item.version().datePublished;
		tracked.kind = item.kind().manifestName();
		tracked.path = pendingItem.destRel;
		tracked.filename = PathSafety.basename(pendingItem.destRel);
		tracked.name = pendingItem.isRoot && rootEntry != null && rootEntry.name != null && !rootEntry.name.isBlank() ? rootEntry.name : item.displayName();
		tracked.versionType = item.version().versionType;
		if (tracked.sourceBundle == null) {
			tracked.sourceBundle = rootEntry != null ? rootEntry.sourceBundle : null;
		}
		tracked.source = item.source().jsonName();
		if (item.source() == EntrySource.GITHUB) {
			tracked.repo = item.version().repo;
			if (item.version().id != null) {
				String[] parts = item.version().id.split("-");
				if (parts.length >= 3) {
					tracked.releaseId = parts[1];
					tracked.assetId = parts[2];
				}
			}
		} else if (item.source() == EntrySource.CURSEFORGE) {
			if (item.projectId().startsWith(RemoteSources.PROJECT_CURSEFORGE_PREFIX)) {
				tracked.modId = item.projectId().substring(RemoteSources.PROJECT_CURSEFORGE_PREFIX.length());
			}
			if (item.version().id != null && item.version().id.startsWith(RemoteSources.VERSION_CURSEFORGE_PREFIX)) {
				tracked.fileId = item.version().id.substring(RemoteSources.VERSION_CURSEFORGE_PREFIX.length());
			}
		}
		upsertTracked(state, tracked);
		ReportItem reportItem = ReportItem.update(item.displayName(), pendingItem.destRel, oldVersion, item.versionNumber(), reasonKey, item.kind().manifestName()).withVersion(item.versionNumber());
		reportItem.oldModVersion = oldModVersion;
		reportItem.modVersion = modVersion;
		report.updated.add(reportItem);
		if (!pendingItem.isRoot && existing == null) {
			String requester = requesterName(state, rootEntry, item, rootDisplayName);
			report.newDependencies.add(ReportItem.update(item.displayName(), pendingItem.destRel, null, item.versionNumber(), "remote.reason.new_dependency", requester).withVersion(item.versionNumber()));
		}
		PendingRestartItem restart = new PendingRestartItem(item.displayName(), pendingItem.destRel, item.versionNumber(), item.kind().manifestName(), "restart.reason.content_installed");
		mergePending(state, restart);
		report.restartRequired.add(ReportItem.update(item.displayName(), pendingItem.destRel, null, item.versionNumber(), "restart.reason.content_installed", null).withVersion(item.versionNumber()));
		return true;
	}

	private static String requesterName(StateData state, TrackedEntry rootEntry, RemoteInstallPlanner.PlannedRemote item, String rootDisplayName) {
		String requesterId = item.requestedBy();
		if (requesterId == null || requesterId.isBlank()) {
			return "?";
		}
		if (rootEntry != null && requesterId.equals(rootEntry.projectId)) {
			return rootDisplayName != null && !rootDisplayName.isBlank() ? rootDisplayName : displayName(rootEntry);
		}
		TrackedEntry tracked = findTracked(state, requesterId);
		if (tracked != null) {
			return displayName(tracked);
		}
		return requesterId;
	}

	private static void deleteStaged(List<PendingItem> items) {
		for (PendingItem item : items) {
			deleteStagedFile(item.staged);
		}
	}

	private static void deleteStagedFile(Path staged) {
		try {
			Files.deleteIfExists(staged);
		} catch (IOException ignored) {
		}
	}

	private static boolean sameVersion(ModrinthModels.VersionInfo version, TrackedEntry entry) {
		if (version.id != null && version.id.equals(entry.versionId)) {
			return true;
		}
		return version.versionNumber != null && version.versionNumber.equals(entry.versionNumber);
	}

	private static TrackedEntry findTracked(StateData state, String projectId) {
		if (projectId == null) {
			return null;
		}
		for (TrackedEntry entry : state.tracked) {
			if (projectId.equals(entry.projectId)) {
				return entry;
			}
		}
		return null;
	}

	private static void upsertTracked(StateData state, TrackedEntry tracked) {
		for (int i = 0; i < state.tracked.size(); i++) {
			if (tracked.projectId != null && tracked.projectId.equals(state.tracked.get(i).projectId)) {
				state.tracked.set(i, tracked);
				return;
			}
		}
		state.tracked.add(tracked);
	}

	private static void mergePending(StateData state, PendingRestartItem item) {
		String key = item.path + "|" + item.kind;
		for (int i = 0; i < state.pendingRestart.size(); i++) {
			PendingRestartItem existing = state.pendingRestart.get(i);
			if (key.equals(existing.path + "|" + existing.kind)) {
				state.pendingRestart.set(i, item);
				return;
			}
		}
		state.pendingRestart.add(item);
	}

	private void verifyDownloaded(Path staged, ModrinthModels.VersionFile file) throws AutoUpgradeException {
		RemoteFileVerifier.verify(staged, file);
	}

	private void saveState(StateData state) {
		try {
			StateStore.save(context, state);
		} catch (IOException e) {
			LOGGER.log(Level.SEVERE, "Could not save AutoUpgrade state ({0})", e.getClass().getSimpleName());
		}
	}

	private static String displayName(TrackedEntry entry) {
		return entry.name != null && !entry.name.isBlank() ? entry.name : entry.projectId;
	}

	private static String safeDetail(AutoUpgradeException e) {
		return e.detail() != null && !e.detail().isBlank() ? e.detail() : e.reasonKey();
	}
}
