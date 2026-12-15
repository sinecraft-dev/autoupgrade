package dev.sinecraft.autoupgrade.core;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class RemoteInstallPlanner {
	private static final int MAX_DEPENDENCIES = 64;

	private final ModrinthApi api;
	private final GameContext context;
	private final AutoUpgradeConfig config;
	private final Set<String> providedProjectIds;
	private final Map<String, PlannedRemote> plannedByProject = new LinkedHashMap<>();
	private final Map<String, List<ModrinthModels.VersionInfo>> projectVersionsCache = new LinkedHashMap<>();
	private final Map<String, ModrinthModels.VersionInfo> versionCache = new LinkedHashMap<>();
	private final List<ReportItem> noCompatible = new ArrayList<>();
	private final List<ReportItem> failed = new ArrayList<>();
	private final List<ReportItem> dependencySkipped = new ArrayList<>();
	private final List<ReportItem> notes = new ArrayList<>();
	private final Set<String> noteSeen = new LinkedHashSet<>();

	public RemoteInstallPlanner(ModrinthApi api, GameContext context, AutoUpgradeConfig config) {
		this(api, context, config, Set.of());
	}

	public RemoteInstallPlanner(ModrinthApi api, GameContext context, AutoUpgradeConfig config, Set<String> providedProjectIds) {
		this.api = api;
		this.context = context;
		this.config = config;
		this.providedProjectIds = providedProjectIds == null ? Set.of() : Set.copyOf(providedProjectIds);
	}

	public record PlannedRemote(String projectId, BundleKind kind, ModrinthModels.VersionInfo version, ModrinthModels.VersionFile file, boolean dependency, String requestedBy) {
		public EntrySource source() {
			return RemoteSources.sourceOf(version);
		}

		public String displayName() {
			if (version.name != null && !version.name.isBlank()) {
				return version.name;
			}
			return file.filename;
		}

		public String versionNumber() {
			return version.versionNumber != null ? version.versionNumber : "unknown";
		}
	}

	public static final class PlanResult {
		public final boolean success;
		public final PlannedRemote root;
		public final List<PlannedRemote> planned;
		public final List<ReportItem> noCompatible;
		public final List<ReportItem> failed;
		public final List<ReportItem> dependencySkipped;
		public final List<ReportItem> notes;

		private PlanResult(boolean success, PlannedRemote root, List<PlannedRemote> planned, List<ReportItem> noCompatible, List<ReportItem> failed, List<ReportItem> dependencySkipped, List<ReportItem> notes) {
			this.success = success;
			this.root = root;
			this.planned = List.copyOf(planned);
			this.noCompatible = List.copyOf(noCompatible);
			this.failed = List.copyOf(failed);
			this.dependencySkipped = List.copyOf(dependencySkipped);
			this.notes = List.copyOf(notes);
		}
	}

	public PlanResult planProject(BundleKind kind, String projectId, String pinnedVersionId, String displayName) {
		ModrinthModels.VersionInfo rootVersion = null;
		if (pinnedVersionId != null && !pinnedVersionId.isBlank()) {
			try {
				ModrinthModels.VersionInfo pinned = getVersionCached(pinnedVersionId);
				if (VersionResolver.isCompatible(pinned, kind, context, config) && projectId.equals(pinned.projectId)) {
					rootVersion = pinned;
				}
			} catch (AutoUpgradeException ignored) {
			}
		}
		if (rootVersion == null) {
			try {
				List<ModrinthModels.VersionInfo> versions = projectVersions(projectId);
				rootVersion = VersionResolver.selectBest(versions, kind, context, config).orElse(null);
			} catch (AutoUpgradeException e) {
				String reasonKey = "remote.reason.check_failed";
				if ("remote.reason.curseforge_key_missing".equals(e.reasonKey()) || "remote.reason.source_unavailable".equals(e.reasonKey())) {
					reasonKey = e.reasonKey();
				}
				failed.add(ReportItem.update(displayName, null, null, null, reasonKey, safeDetail(e)).withVersion(null));
				return blocked(null, null);
			}
			if (rootVersion == null) {
				noCompatible.add(ReportItem.update(displayName, null, null, null, "remote.reason.no_compatible_version", kind.manifestName() + " / " + context.minecraftVersion()).withVersion(null));
				return blocked(null, null);
			}
		}
		if (rootVersion.projectId == null || rootVersion.projectId.isBlank()) {
			rootVersion.projectId = projectId;
		}
		return build(rootVersion, kind, kind.isContent() ? kind : BundleKind.MOD, displayName);
	}

	public PlanResult planExact(BundleKind kind, ModrinthModels.VersionInfo rootVersion, String displayName) {
		if (rootVersion == null) {
			failed.add(ReportItem.of(displayName, null, "remote.reason.invalid_file", "missing version"));
			return blocked(null, null);
		}
		String name = displayName != null && !displayName.isBlank() ? displayName : rootVersion.name != null ? rootVersion.name : rootVersion.versionNumber;
		if (!VersionResolver.isCompatible(rootVersion, kind, context, config)) {
			noCompatible.add(ReportItem.update(name, null, null, rootVersion.versionNumber, "remote.reason.no_compatible_version", kind.manifestName() + " / " + context.minecraftVersion()).withVersion(rootVersion.versionNumber));
			return blocked(null, null);
		}
		return build(rootVersion, kind, kind, name);
	}

	public PlanResult expandGithubDependencies(PlanResult basePlan, Path stagedRootJar) {
		if (basePlan == null || !basePlan.success || basePlan.root == null || stagedRootJar == null) {
			return basePlan;
		}
		PlannedRemote root = basePlan.root;
		if (root.source() != EntrySource.GITHUB || root.kind() != BundleKind.MOD) {
			return basePlan;
		}
		if (!(api instanceof RemoteSources remoteSources)) {
			return basePlan;
		}
		List<String> dependencyIds = ModCompatibility.requiredDependencyIds(stagedRootJar);
		for (String modId : dependencyIds) {
			if (plannedByProject.size() >= MAX_DEPENDENCIES) {
				failed.add(ReportItem.update(root.displayName(), null, null, root.versionNumber(), "remote.reason.too_many_dependencies", String.valueOf(plannedByProject.size())));
				return blocked(root, List.of());
			}
			ModrinthModels.VersionInfo depVersion;
			try {
				Optional<ModrinthModels.VersionInfo> resolved = remoteSources.resolveDependencyVersion(modId, context, config);
				if (resolved.isEmpty()) {
					noCompatible.add(ReportItem.update(modId, null, null, null, "remote.reason.dependency_no_compatible", modId + " (required by " + root.displayName() + ")"));
					return blocked(root, List.of());
				}
				depVersion = resolved.get();
			} catch (AutoUpgradeException e) {
				failed.add(ReportItem.update(modId, null, null, null, "remote.reason.dependency_check_failed", safeDetail(e)));
				return blocked(root, List.of());
			}
			String depId = depVersion.projectId;
			if (depId == null || depId.isBlank()) {
				failed.add(ReportItem.update(modId, null, null, depVersion.versionNumber, "remote.reason.invalid_response", "dependency has no project id"));
				return blocked(root, List.of());
			}
			if (plannedByProject.containsKey(depId)) {
				continue;
			}
			if (!config.autoInstallRequiredDependencies) {
				if (providedProjectIds.contains(depId)) {
					continue;
				}
				dependencySkipped.add(ReportItem.update(modId, null, null, null, "remote.reason.dependency_install_disabled", modId + " (required by " + root.displayName() + ")"));
				return blocked(root, List.of());
			}
			if (!VersionResolver.isCompatible(depVersion, BundleKind.MOD, context, config)) {
				noCompatible.add(ReportItem.update(modId, null, null, depVersion.versionNumber, "remote.reason.dependency_no_compatible", depId + " (required by " + root.displayName() + ")").withVersion(depVersion.versionNumber));
				return blocked(root, List.of());
			}
			Optional<ModrinthModels.VersionFile> depFile = VersionResolver.usableFile(depVersion);
			if (depFile.isEmpty()) {
				failed.add(ReportItem.update(modId, null, null, depVersion.versionNumber, "remote.reason.invalid_file", depId).withVersion(depVersion.versionNumber));
				return blocked(root, List.of());
			}
			PlannedRemote planned = new PlannedRemote(depId, BundleKind.MOD, depVersion, depFile.get(), true, root.projectId());
			plannedByProject.put(depId, planned);
			if (!resolveDependencies(planned, BundleKind.MOD)) {
				return new PlanResult(false, root, List.of(), noCompatible, failed, dependencySkipped, notes);
			}
		}
		return new PlanResult(true, root, new ArrayList<>(plannedByProject.values()), noCompatible, failed, dependencySkipped, notes);
	}

	private PlanResult build(ModrinthModels.VersionInfo rootVersion, BundleKind rootKind, BundleKind planKind, String displayName) {
		Optional<ModrinthModels.VersionFile> rootFile = VersionResolver.usableFile(rootVersion);
		if (rootFile.isEmpty()) {
			failed.add(ReportItem.update(displayName, null, null, rootVersion.versionNumber, "remote.reason.invalid_file", rootVersion.projectId).withVersion(rootVersion.versionNumber));
			return blocked(null, null);
		}
		String projectId = rootVersion.projectId;
		if (projectId == null || projectId.isBlank()) {
			failed.add(ReportItem.update(displayName, null, null, rootVersion.versionNumber, "remote.reason.invalid_response", "missing project id"));
			return blocked(null, null);
		}
		PlannedRemote root = new PlannedRemote(projectId, rootKind, rootVersion, rootFile.get(), false, null);
		plannedByProject.put(projectId, root);
		boolean ok = resolveDependencies(root, planKind);
		if (!ok) {
			PlannedRemote failedRoot = root;
			if (!dependencySkipped.isEmpty()) {
				return new PlanResult(false, failedRoot, List.of(), noCompatible, failed, dependencySkipped, notes);
			}
			if (!failed.isEmpty()) {
				failed.add(ReportItem.update(displayName, null, null, rootVersion.versionNumber, "remote.reason.required_dependency_failed", rootVersion.projectId).withVersion(rootVersion.versionNumber));
			} else {
				noCompatible.add(ReportItem.update(displayName, null, null, rootVersion.versionNumber, "remote.reason.required_dependency_unavailable", rootVersion.projectId).withVersion(rootVersion.versionNumber));
			}
			return new PlanResult(false, failedRoot, List.of(), noCompatible, failed, dependencySkipped, notes);
		}
		if (plannedByProject.size() > MAX_DEPENDENCIES) {
			failed.add(ReportItem.update(displayName, null, null, rootVersion.versionNumber, "remote.reason.too_many_dependencies", String.valueOf(plannedByProject.size())));
			return new PlanResult(false, root, List.of(), noCompatible, failed, dependencySkipped, notes);
		}
		return new PlanResult(true, root, new ArrayList<>(plannedByProject.values()), noCompatible, failed, dependencySkipped, notes);
	}

	private PlanResult blocked(PlannedRemote root, List<PlannedRemote> planned) {
		return new PlanResult(false, root, planned == null ? List.of() : planned, noCompatible, failed, dependencySkipped, notes);
	}

	private boolean resolveDependencies(PlannedRemote parent, BundleKind parentKind) {
		ModrinthModels.VersionInfo version = parent.version();
		if (version.dependencies == null || version.dependencies.isEmpty()) {
			return true;
		}
		for (ModrinthModels.Dependency dependency : version.dependencies) {
			if (dependency == null) {
				continue;
			}
			String type = dependency.dependencyType == null ? "" : dependency.dependencyType.toLowerCase(Locale.ROOT);
			switch (type) {
				case "required" -> {
					if (!resolveRequired(parent, dependency)) {
						return false;
					}
				}
				case "optional" -> addNote("report.note.optional_dependency", dependencyLabel(dependency));
				case "embedded" -> addNote("report.note.embedded_dependency", dependencyLabel(dependency));
				case "incompatible" -> addNote("report.note.incompatible_dependency", dependencyLabel(dependency));
				default -> addNote("report.note.ignored_dependency", dependencyLabel(dependency));
			}
		}
		return true;
	}

	private boolean resolveRequired(PlannedRemote parent, ModrinthModels.Dependency dependency) {
		if ((dependency.projectId == null || dependency.projectId.isBlank()) && (dependency.versionId == null || dependency.versionId.isBlank())) {
			addNote("report.note.unresolvable_dependency", dependencyLabel(dependency) + " (required by " + parent.displayName() + ")");
			return true;
		}
		String depProjectId = dependency.projectId;
		ModrinthModels.VersionInfo depVersion = null;
		if (depProjectId != null && !depProjectId.isBlank() && plannedByProject.containsKey(depProjectId)) {
			return true;
		}
		if (depProjectId != null && depProjectId.isBlank()) {
			depProjectId = null;
		}
		if (!config.autoInstallRequiredDependencies && depProjectId != null && providedProjectIds.contains(depProjectId)) {
			return true;
		}
		if (dependency.versionId != null && !dependency.versionId.isBlank()) {
			try {
				ModrinthModels.VersionInfo pinned = getVersionCached(dependency.versionId);
				if (depProjectId == null && pinned.projectId != null && !pinned.projectId.isBlank()) {
					depProjectId = pinned.projectId;
					if (plannedByProject.containsKey(depProjectId)) {
						return true;
					}
					if (!config.autoInstallRequiredDependencies && providedProjectIds.contains(depProjectId)) {
						return true;
					}
				}
				if (VersionResolver.isCompatible(pinned, BundleKind.MOD, context, config) && pinned.projectId != null && pinned.projectId.equals(depProjectId)) {
					depVersion = pinned;
				}
			} catch (AutoUpgradeException pinnedError) {
				if (depProjectId == null) {
					failed.add(ReportItem.update(dependencyLabel(dependency), null, null, null, "remote.reason.dependency_check_failed", safeDetail(pinnedError)));
					return false;
				}
			}
		}
		if (depVersion == null && depProjectId != null && plannedByProject.containsKey(depProjectId)) {
			return true;
		}
		if (!config.autoInstallRequiredDependencies) {
			if (depProjectId != null && providedProjectIds.contains(depProjectId)) {
				return true;
			}
			dependencySkipped.add(ReportItem.update(dependencyLabel(dependency), null, null, null, "remote.reason.dependency_install_disabled", dependencyLabel(dependency) + " (required by " + parent.displayName() + ")"));
			return false;
		}
		if (depVersion == null && depProjectId != null) {
			try {
				List<ModrinthModels.VersionInfo> versions = projectVersions(depProjectId);
				depVersion = VersionResolver.selectBest(versions, BundleKind.MOD, context, config).orElse(null);
			} catch (AutoUpgradeException e) {
				failed.add(ReportItem.update(dependencyLabel(dependency), null, null, null, "remote.reason.dependency_check_failed", safeDetail(e)));
				return false;
			}
		}
		if (depVersion == null) {
			noCompatible.add(ReportItem.update(dependencyLabel(dependency), null, null, null, "remote.reason.dependency_no_compatible", (depProjectId != null ? depProjectId : dependency.versionId) + " (required by " + parent.displayName() + ")"));
			return false;
		}
		String depId = depVersion.projectId;
		if (depId == null || depId.isBlank()) {
			failed.add(ReportItem.update(dependencyLabel(dependency), null, null, depVersion.versionNumber, "remote.reason.invalid_response", "dependency has no project id"));
			return false;
		}
		if (plannedByProject.containsKey(depId)) {
			return true;
		}
		if (plannedByProject.size() >= MAX_DEPENDENCIES) {
			failed.add(ReportItem.update(dependencyLabel(dependency), null, null, depVersion.versionNumber, "remote.reason.too_many_dependencies", String.valueOf(plannedByProject.size())));
			return false;
		}
		if (!VersionResolver.isCompatible(depVersion, BundleKind.MOD, context, config)) {
			noCompatible.add(ReportItem.update(dependencyLabel(dependency), null, null, depVersion.versionNumber, "remote.reason.dependency_no_compatible", depId + " (required by " + parent.displayName() + ")"));
			return false;
		}
		Optional<ModrinthModels.VersionFile> depFile = VersionResolver.usableFile(depVersion);
		if (depFile.isEmpty()) {
			failed.add(ReportItem.update(dependencyLabel(dependency), null, null, depVersion.versionNumber, "remote.reason.invalid_file", depId));
			return false;
		}
		String depName = depVersion.name != null && !depVersion.name.isBlank() ? depVersion.name : depId;
		PlannedRemote planned = new PlannedRemote(depId, BundleKind.MOD, depVersion, depFile.get(), true, parent.projectId());
		plannedByProject.put(depId, planned);
		return resolveDependencies(planned, BundleKind.MOD);
	}

	private List<ModrinthModels.VersionInfo> projectVersions(String projectId) throws AutoUpgradeException {
		List<ModrinthModels.VersionInfo> cached = projectVersionsCache.get(projectId);
		if (cached != null) {
			return cached;
		}
		List<ModrinthModels.VersionInfo> versions = api.getProjectVersions(projectId);
		if (versions == null) {
			versions = List.of();
		}
		projectVersionsCache.put(projectId, versions);
		return versions;
	}

	private ModrinthModels.VersionInfo getVersionCached(String versionId) throws AutoUpgradeException {
		if (versionCache.containsKey(versionId)) {
			return versionCache.get(versionId);
		}
		ModrinthModels.VersionInfo version = api.getVersion(versionId);
		if (version == null) {
			throw new AutoUpgradeException("remote.reason.invalid_response", "missing version " + versionId);
		}
		versionCache.put(versionId, version);
		return version;
	}

	private void addNote(String reasonKey, String detail) {
		String key = reasonKey + "\u0000" + detail;
		if (noteSeen.add(key)) {
			notes.add(ReportItem.of("", null, reasonKey, detail));
		}
	}

	private static String dependencyLabel(ModrinthModels.Dependency dependency) {
		if (dependency.projectId != null && !dependency.projectId.isBlank()) {
			return dependency.projectId;
		}
		if (dependency.versionId != null && !dependency.versionId.isBlank()) {
			return dependency.versionId;
		}
		if (dependency.fileName != null && !dependency.fileName.isBlank()) {
			return dependency.fileName;
		}
		return "unknown";
	}

	private static String safeDetail(AutoUpgradeException e) {
		return e.detail() != null && !e.detail().isBlank() ? e.detail() : e.reasonKey();
	}
}
