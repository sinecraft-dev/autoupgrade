package dev.sinecraft.autoupgrade.core;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class RemoteSources implements ModrinthApi {
	public static final String PROJECT_GITHUB_PREFIX = "github:";
	public static final String PROJECT_CURSEFORGE_PREFIX = "curseforge:";
	public static final String VERSION_GITHUB_PREFIX = "gh-";
	public static final String VERSION_CURSEFORGE_PREFIX = "cf-";

	private final ModrinthApi modrinth;
	private final GitHubApi github;
	private final CurseForgeApi curseForge;

	public RemoteSources(ModrinthApi modrinth, GitHubApi github, CurseForgeApi curseForge) {
		if (modrinth == null) {
			throw new IllegalArgumentException("modrinth api is required");
		}
		this.modrinth = modrinth;
		this.github = github;
		this.curseForge = curseForge;
	}

	public static RemoteSources fromEnvironment(GameContext context) {
		return new RemoteSources(
			new ModrinthHttpClient(context.userAgent()),
			GitHubClient.fromEnvironment(context.userAgent()),
			CurseForgeClient.fromEnvironment(context.userAgent())
		);
	}

	public ModrinthApi modrinth() {
		return modrinth;
	}

	public GitHubApi github() {
		return github;
	}

	public CurseForgeApi curseForge() {
		return curseForge;
	}

	public static String githubProjectKey(String repo) {
		return PROJECT_GITHUB_PREFIX + repo;
	}

	public static String curseForgeProjectKey(String modId) {
		return PROJECT_CURSEFORGE_PREFIX + modId;
	}

	public static boolean isGitHubProject(String projectId) {
		return projectId != null && projectId.startsWith(PROJECT_GITHUB_PREFIX);
	}

	public static boolean isCurseForgeProject(String projectId) {
		return projectId != null && projectId.startsWith(PROJECT_CURSEFORGE_PREFIX);
	}

	public static EntrySource sourceOf(ModrinthModels.VersionInfo version) {
		if (version == null || version.source == null || version.source.isBlank()) {
			return EntrySource.MODRINTH;
		}
		return EntrySource.fromJson(version.source).orElse(EntrySource.MODRINTH);
	}

	public static EntrySource sourceOf(ModrinthModels.VersionFile file) {
		if (file == null || file.source == null || file.source.isBlank()) {
			return EntrySource.MODRINTH;
		}
		return EntrySource.fromJson(file.source).orElse(EntrySource.MODRINTH);
	}

	@Override
	public LookupResult lookupVersionsBySha1(List<String> sha1Hashes) throws AutoUpgradeException {
		return modrinth.lookupVersionsBySha1(sha1Hashes);
	}

	@Override
	public List<ModrinthModels.VersionInfo> getProjectVersions(String projectId) throws AutoUpgradeException {
		if (projectId != null && projectId.startsWith(PROJECT_GITHUB_PREFIX)) {
			String repo = projectId.substring(PROJECT_GITHUB_PREFIX.length());
			if (github == null) {
				throw new AutoUpgradeException("remote.reason.source_unavailable", "github");
			}
			List<ModrinthModels.VersionInfo> versions = github.getProjectVersions(repo);
			return versions == null ? List.of() : List.copyOf(versions);
		}
		if (projectId != null && projectId.startsWith(PROJECT_CURSEFORGE_PREFIX)) {
			String modId = projectId.substring(PROJECT_CURSEFORGE_PREFIX.length());
			if (curseForge == null) {
				throw new AutoUpgradeException("remote.reason.source_unavailable", "curseforge");
			}
			List<ModrinthModels.VersionInfo> versions = curseForge.getProjectVersions(modId);
			return versions == null ? List.of() : List.copyOf(versions);
		}
		return modrinth.getProjectVersions(projectId);
	}

	@Override
	public ModrinthModels.VersionInfo getVersion(String versionId) throws AutoUpgradeException {
		if (versionId != null && (versionId.startsWith(VERSION_GITHUB_PREFIX) || versionId.startsWith(VERSION_CURSEFORGE_PREFIX))) {
			throw new AutoUpgradeException("remote.reason.invalid_response", "version id requires a source project");
		}
		return modrinth.getVersion(versionId);
	}

	@Override
	public Map<String, ModrinthModels.ProjectInfo> getProjects(Collection<String> projectIds) throws AutoUpgradeException {
		if (projectIds == null || projectIds.isEmpty()) {
			return Map.of();
		}
		List<String> modrinthIds = new ArrayList<>();
		for (String id : projectIds) {
			if (id != null && !id.startsWith(PROJECT_GITHUB_PREFIX) && !id.startsWith(PROJECT_CURSEFORGE_PREFIX)) {
				modrinthIds.add(id);
			}
		}
		return modrinthIds.isEmpty() ? Map.of() : modrinth.getProjects(modrinthIds);
	}

	@Override
	public void downloadFile(ModrinthModels.VersionFile file, Path destination) throws AutoUpgradeException {
		if (file == null) {
			throw new AutoUpgradeException("remote.reason.invalid_file", "missing file");
		}
		String source = file.source == null ? "" : file.source.toLowerCase(Locale.ROOT);
		if (EntrySource.GITHUB.jsonName().equals(source)) {
			if (github == null) {
				throw new AutoUpgradeException("remote.reason.source_unavailable", "github");
			}
			github.downloadFile(file, destination);
			return;
		}
		if (EntrySource.CURSEFORGE.jsonName().equals(source)) {
			if (curseForge == null) {
				throw new AutoUpgradeException("remote.reason.source_unavailable", "curseforge");
			}
			curseForge.downloadFile(file, destination);
			return;
		}
		modrinth.downloadFile(file, destination);
	}

	public java.util.Optional<ModrinthModels.VersionInfo> resolveDependencyVersion(String modId, GameContext context, AutoUpgradeConfig config) throws AutoUpgradeException {
		if (modId == null || modId.isBlank() || context == null || config == null) {
			return java.util.Optional.empty();
		}
		String key = modId.trim();
		if (config.enableGitHubSource && github != null && config.githubRepositories != null) {
			String mapped = config.githubRepositories.get(key);
			if (mapped == null) {
				for (Map.Entry<String, String> entry : config.githubRepositories.entrySet()) {
					if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(key)) {
						mapped = entry.getValue();
						break;
					}
				}
			}
			java.util.Optional<String> repo = SourceHints.normalizeRepo(mapped);
			if (repo.isPresent()) {
				try {
					List<ModrinthModels.VersionInfo> githubVersions = github.getProjectVersions(repo.get());
					java.util.Optional<ModrinthModels.VersionInfo> best = VersionResolver.selectBest(githubVersions, BundleKind.MOD, context, config);
					if (best.isPresent()) {
						return best;
					}
				} catch (AutoUpgradeException ignored) {
				}
			}
		}
		ModrinthModels.ProjectInfo project = null;
		try {
			project = modrinth.getProjectBySlug(key);
		} catch (AutoUpgradeException ignored) {
		}
		if (project != null && project.id != null && (key.equalsIgnoreCase(project.slug) || key.equalsIgnoreCase(project.id))) {
			if (config.enableGitHubSource && github != null) {
				String urls = (project.sourceUrl == null ? "" : project.sourceUrl) + " " + (project.issuesUrl == null ? "" : project.issuesUrl);
				for (String repo : SourceHints.reposFromText(urls)) {
					try {
						List<ModrinthModels.VersionInfo> githubVersions = github.getProjectVersions(repo);
						java.util.Optional<ModrinthModels.VersionInfo> best = VersionResolver.selectBest(githubVersions, BundleKind.MOD, context, config);
						if (best.isPresent()) {
							return best;
						}
					} catch (AutoUpgradeException ignored) {
					}
				}
			}
			try {
				List<ModrinthModels.VersionInfo> versions = modrinth.getProjectVersions(project.id);
				java.util.Optional<ModrinthModels.VersionInfo> best = VersionResolver.selectBest(versions, BundleKind.MOD, context, config);
				if (best.isPresent()) {
					return best;
				}
			} catch (AutoUpgradeException ignored) {
			}
		}
		if (config.enableCurseForgeSource && curseForge != null && curseForge.isConfigured()) {
			try {
				java.util.Optional<String> cfModId = curseForge.findModIdBySlug(key);
				if (cfModId.isPresent()) {
					List<ModrinthModels.VersionInfo> versions = curseForge.getProjectVersions(cfModId.get());
					java.util.Optional<ModrinthModels.VersionInfo> best = VersionResolver.selectBest(versions, BundleKind.MOD, context, config);
					if (best.isPresent()) {
						return best;
					}
				}
			} catch (AutoUpgradeException ignored) {
			}
		}
		return java.util.Optional.empty();
	}
}
