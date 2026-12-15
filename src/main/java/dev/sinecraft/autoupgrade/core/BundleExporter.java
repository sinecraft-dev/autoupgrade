package dev.sinecraft.autoupgrade.core;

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
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class BundleExporter {
	private final GameContext context;
	private final ModrinthApi api;
	private final Clock clock;

	public BundleExporter(GameContext context, ModrinthApi api, Clock clock) {
		this.context = context;
		this.api = api;
		this.clock = clock;
	}

	public record ExportOutcome(Path bundlePath, OperationReport report) {
	}

	private static final class ContentCandidate {
		final BundleKind kind;
		final Path file;
		final String relativePath;
		final String fileName;
		final HashUtils.Hashes hashes;

		ContentCandidate(BundleKind kind, Path file, String relativePath, String fileName, HashUtils.Hashes hashes) {
			this.kind = kind;
			this.file = file;
			this.relativePath = relativePath;
			this.fileName = fileName;
			this.hashes = hashes;
		}
	}

	private static final class RawCandidate {
		final Path file;
		final ManifestEntry entry;

		RawCandidate(Path file, ManifestEntry entry) {
			this.file = file;
			this.entry = entry;
		}
	}

	public ExportOutcome exportBundle(Path outputZip) throws AutoUpgradeException {
		return exportBundle(outputZip, new AutoUpgradeConfig());
	}

	public ExportOutcome exportBundle(Path outputZip, AutoUpgradeConfig config) throws AutoUpgradeException {
		if (outputZip == null) {
			throw new AutoUpgradeException("bundle.error.export_failed", "output path is missing");
		}
		AutoUpgradeConfig effectiveConfig = config == null ? new AutoUpgradeConfig() : config.copy();
		effectiveConfig.normalize();
		Instant started = clock.instant();
		OperationReport report = OperationReport.create("export", started);
		Path output = outputZip.toAbsolutePath().normalize();
		report.bundleName = output.getFileName() == null ? "autoupgrade-bundle.zip" : output.getFileName().toString();
		Path tempZip = null;
		try {
			Path parent = output.getParent();
			if (parent == null) {
				throw new AutoUpgradeException("bundle.error.export_failed", "output directory is missing");
			}
			Files.createDirectories(parent);
			tempZip = IoUtils.stagingSibling(output);

			List<RawCandidate> rawItems = new ArrayList<>();
			List<ContentCandidate> contentItems = new ArrayList<>();
			long[] totalBytes = {0};

			collectRawDirectory("saves", BundleKind.SAVE, rawItems, report, totalBytes);
			collectRawDirectory("config", BundleKind.CONFIG, rawItems, report, totalBytes);
			collectPackDirectory("resourcepacks", BundleKind.RESOURCEPACK, rawItems, contentItems, report, totalBytes);
			collectPackDirectory("shaderpacks", BundleKind.SHADER, rawItems, contentItems, report, totalBytes);
			collectMods(rawItems, contentItems, report, totalBytes);
			collectSingleRawFile(context.gameDir().resolve("options.txt"), "options.txt", BundleKind.OPTIONS, "options.txt", rawItems, report, totalBytes);
			collectSingleRawFile(context.gameDir().resolve("servers.dat"), "servers.dat", BundleKind.FILE, "servers.dat", rawItems, report, totalBytes);

			List<ManifestEntry> contentEntries = new ArrayList<>();
			LinkedHashMap<String, Path> blobsToWrite = new LinkedHashMap<>();
			int githubCount = 0;
			int modrinthCount = 0;
			int curseForgeCount = 0;
			int localCount = 0;

			if (!contentItems.isEmpty()) {
				List<String> hashes = new ArrayList<>();
				for (ContentCandidate item : contentItems) {
					hashes.add(item.hashes.sha1());
				}
				Map<String, ModrinthModels.VersionInfo> matches = Map.of();
				boolean lookupFailed = false;
				try {
					ModrinthApi.LookupResult lookup = api.lookupVersionsBySha1(hashes);
					matches = lookup.matches();
					if (lookup.failedBatches() > 0) {
						report.addNote("report.note.modrinth_lookup_partial", lookup.failedBatches() + " / " + lookup.totalBatches());
					}
				} catch (AutoUpgradeException | RuntimeException e) {
					lookupFailed = true;
				}
				if (lookupFailed) {
					report.addNote("report.note.modrinth_lookup_failed", "files unmatched by Modrinth use GitHub, CurseForge or local blobs");
				}

				Set<String> projectIds = new LinkedHashSet<>();
				for (ContentCandidate item : contentItems) {
					ModrinthModels.VersionInfo version = matches.get(item.hashes.sha1());
					if (version != null && version.projectId != null && !version.projectId.isBlank()) {
						projectIds.add(version.projectId);
					}
				}
				Map<String, ModrinthModels.ProjectInfo> projects = Map.of();
				if (!projectIds.isEmpty()) {
					try {
						projects = api.getProjects(projectIds);
					} catch (AutoUpgradeException | RuntimeException e) {
						report.addNote("report.note.modrinth_metadata_failed", "matched files kept as local blobs");
					}
				}

				Map<ContentCandidate, ManifestEntry> githubEntries = new IdentityHashMap<>();
				Map<ContentCandidate, ManifestEntry> modrinthEntries = new IdentityHashMap<>();
				Map<ContentCandidate, ManifestEntry> curseForgeEntries = new IdentityHashMap<>();

				for (ContentCandidate item : contentItems) {
					ManifestEntry remote = buildRemoteEntry(item, matches, projects);
					if (remote != null) {
						modrinthEntries.put(item, remote);
					}
				}

				if (effectiveConfig.enableGitHubSource && api instanceof RemoteSources remoteSources && remoteSources.github() != null) {
					GitHubApi github = remoteSources.github();
					Map<String, Optional<ModrinthModels.VersionInfo>> lookupCache = new HashMap<>();
					Set<String> reportedErrors = new HashSet<>();
					for (ContentCandidate item : contentItems) {
						for (String repo : githubCandidateRepos(item, matches, projects, effectiveConfig)) {
							String cacheKey = repo.toLowerCase(Locale.ROOT) + "|" + item.kind.manifestName() + "|" + item.hashes.sha256();
							Optional<ModrinthModels.VersionInfo> match;
							if (lookupCache.containsKey(cacheKey)) {
								match = lookupCache.get(cacheKey);
							} else {
								try {
									match = github.findAssetByHash(repo, item.kind, item.hashes, context);
								} catch (AutoUpgradeException e) {
									match = Optional.empty();
									String detail = e.detail() != null && !e.detail().isBlank() ? e.detail() : e.reasonKey();
									if (reportedErrors.add(repo.toLowerCase(Locale.ROOT) + "|" + detail)) {
										report.addNote("report.note.github_lookup_failed", repo + " (" + detail + ")");
									}
								} catch (RuntimeException e) {
									match = Optional.empty();
									if (reportedErrors.add(repo.toLowerCase(Locale.ROOT) + "|" + e.getClass().getSimpleName())) {
										report.addNote("report.note.github_lookup_failed", repo + " (" + e.getClass().getSimpleName() + ")");
									}
								}
								lookupCache.put(cacheKey, match);
							}
							if (match.isPresent()) {
								ManifestEntry entry = buildGitHubEntry(item, match.get(), repo);
								if (entry != null) {
									githubEntries.put(item, entry);
									break;
								}
							}
						}
					}
				}

				List<ContentCandidate> remainingForCurseForge = new ArrayList<>();
				for (ContentCandidate item : contentItems) {
					if (!githubEntries.containsKey(item) && !modrinthEntries.containsKey(item)) {
						remainingForCurseForge.add(item);
					}
				}
				if (!remainingForCurseForge.isEmpty() && effectiveConfig.enableCurseForgeSource && api instanceof RemoteSources curseSources && curseSources.curseForge() != null) {
					CurseForgeApi curseForge = curseSources.curseForge();
					if (!curseForge.isConfigured()) {
						report.addNote("report.note.curseforge_key_missing", String.valueOf(remainingForCurseForge.size()));
					} else {
						Map<ContentCandidate, Long> fingerprints = new IdentityHashMap<>();
						List<Long> fingerprintList = new ArrayList<>();
						for (ContentCandidate item : remainingForCurseForge) {
							try {
								long fingerprint = CurseForgeFingerprint.compute(item.file);
								fingerprints.put(item, fingerprint);
								if (!fingerprintList.contains(fingerprint)) {
									fingerprintList.add(fingerprint);
								}
							} catch (IOException | RuntimeException ignored) {
							}
						}
						Map<Long, ModrinthModels.VersionInfo> cfMatches = Map.of();
						if (!fingerprintList.isEmpty()) {
							try {
								cfMatches = curseForge.lookupByFingerprints(fingerprintList);
							} catch (AutoUpgradeException e) {
								report.addNote("report.note.curseforge_lookup_failed", e.detail() != null && !e.detail().isBlank() ? e.detail() : e.reasonKey());
							} catch (RuntimeException e) {
								report.addNote("report.note.curseforge_lookup_failed", e.getClass().getSimpleName());
							}
						}
						for (ContentCandidate item : remainingForCurseForge) {
							Long fingerprint = fingerprints.get(item);
							if (fingerprint == null) {
								continue;
							}
							ModrinthModels.VersionInfo version = cfMatches.get(fingerprint);
							if (version == null) {
								continue;
							}
							if (version.kindHint != null && !version.kindHint.equals(item.kind.manifestName())) {
								continue;
							}
							ManifestEntry entry = buildCurseForgeEntry(item, version);
							if (entry != null) {
								curseForgeEntries.put(item, entry);
							} else {
								report.addNote("report.note.curseforge_download_unavailable", item.fileName);
							}
						}
					}
				}

				for (ContentCandidate item : contentItems) {
					ManifestEntry entry = githubEntries.get(item);
					if (entry != null) {
						contentEntries.add(entry);
						githubCount++;
						continue;
					}
					entry = modrinthEntries.get(item);
					if (entry != null) {
						contentEntries.add(entry);
						modrinthCount++;
						continue;
					}
					entry = curseForgeEntries.get(item);
					if (entry != null) {
						contentEntries.add(entry);
						curseForgeCount++;
						continue;
					}
					ManifestEntry local = new ManifestEntry();
					local.kind = item.kind.manifestName();
					local.name = item.fileName;
					local.source = EntrySource.LOCAL.jsonName();
					local.path = item.relativePath;
					local.blob = "blobs/" + item.hashes.sha256() + ".bin";
					local.sha1 = item.hashes.sha1();
					local.sha512 = item.hashes.sha512();
					local.sha256 = item.hashes.sha256();
					local.size = item.hashes.size();
					contentEntries.add(local);
					localCount++;
					blobsToWrite.putIfAbsent(local.blob, item.file);
				}
			}

			BundleManifest manifest = new BundleManifest();
			manifest.format = AutoUpgradeConstants.BUNDLE_FORMAT;
			manifest.bundleId = UUID.randomUUID().toString();
			manifest.createdAt = started.toString();
			manifest.source = new BundleManifest.SourceInfo();
			manifest.source.minecraft = context.minecraftVersion();
			manifest.source.loader = context.loaderName();
			manifest.source.loaderVersion = context.loaderVersion();
			manifest.source.java = context.javaVersion();
			manifest.source.modVersion = context.modVersion();
			manifest.entries = new ArrayList<>();
			for (RawCandidate raw : rawItems) {
				manifest.entries.add(raw.entry);
			}
			manifest.entries.addAll(contentEntries);
			ManifestValidator.validate(manifest);

			int remoteCount = githubCount + modrinthCount + curseForgeCount;
			if (remoteCount + localCount + rawItems.size() > AutoUpgradeConstants.MAX_ENTRIES) {
				throw new AutoUpgradeException("bundle.error.too_many_entries", String.valueOf(remoteCount + localCount + rawItems.size()));
			}

			try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(tempZip), StandardCharsets.UTF_8)) {
				zip.setLevel(6);
				Set<String> written = new LinkedHashSet<>();
				for (Map.Entry<String, Path> blob : blobsToWrite.entrySet()) {
					writeFile(zip, blob.getKey(), blob.getValue());
					written.add(blob.getKey());
				}
				for (RawCandidate raw : rawItems) {
					String zipPath = "raw/" + raw.entry.path;
					if (written.add(zipPath)) {
						writeFile(zip, zipPath, raw.file);
					}
				}
				zip.putNextEntry(new ZipEntry("manifest.json"));
				zip.write(JsonSupport.GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8));
				zip.closeEntry();
			}

			IoUtils.atomicMove(tempZip, output);
			tempZip = null;

			report.addNote("report.note.export_remote", String.valueOf(modrinthCount));
			report.addNote("report.note.export_github", String.valueOf(githubCount));
			report.addNote("report.note.export_curseforge", String.valueOf(curseForgeCount));
			report.addNote("report.note.export_local", String.valueOf(localCount));
			report.addNote("report.note.export_raw", String.valueOf(rawItems.size()));
			report.addNote("report.note.bundle_path", output.toString());
			report.finish(clock.instant());
			return new ExportOutcome(output, report);
		} catch (AutoUpgradeException e) {
			throw e;
		} catch (IOException | RuntimeException e) {
			throw new AutoUpgradeException("bundle.error.export_failed", IoUtils.safeDetail(e), e);
		} finally {
			if (tempZip != null) {
				try {
					Files.deleteIfExists(tempZip);
				} catch (IOException ignored) {
				}
			}
		}
	}

	private ManifestEntry buildRemoteEntry(
		ContentCandidate item,
		Map<String, ModrinthModels.VersionInfo> matches,
		Map<String, ModrinthModels.ProjectInfo> projects
	) {
		ModrinthModels.VersionInfo version = matches.get(item.hashes.sha1());
		if (version == null || version.projectId == null || version.id == null) {
			return null;
		}
		ModrinthModels.ProjectInfo project = projects.get(version.projectId);
		if (project == null) {
			return null;
		}
		BundleKind projectKind = BundleKind.fromModrinthType(project.projectType);
		if (projectKind != item.kind) {
			return null;
		}
		ModrinthModels.VersionFile file = matchingFile(version, item.hashes.sha1());
		if (file == null) {
			return null;
		}
		try {
			ManifestValidator.requireHttpsUrl(file.url);
			PathSafety.validateFileName(file.filename);
		} catch (AutoUpgradeException e) {
			return null;
		}
		String fileSha512 = file.hashes != null && HashUtils.isHex(file.hashes.sha512, 128) ? file.hashes.sha512.toLowerCase(Locale.ROOT) : item.hashes.sha512();
		String fileSha1 = file.hashes != null && HashUtils.isHex(file.hashes.sha1, 40) ? file.hashes.sha1.toLowerCase(Locale.ROOT) : item.hashes.sha1();
		BundleManifest.ModrinthRef ref = new BundleManifest.ModrinthRef();
		ref.projectId = version.projectId;
		ref.versionId = version.id;
		ref.versionNumber = version.versionNumber;
		ref.modVersion = item.kind == BundleKind.MOD ? ModCompatibility.readModMetadataLenient(item.file).map(ModCompatibility.ModMetadata::version).orElse(null) : null;
		ref.name = version.name != null && !version.name.isBlank() ? version.name : file.filename;
		ref.versionType = version.versionType;
		ref.datePublished = version.datePublished;
		ref.downloadUrl = file.url;
		ref.filename = file.filename;
		ref.size = file.size != null ? file.size : item.hashes.size();
		ref.sha1 = fileSha1;
		ref.sha512 = fileSha512;
		ref.gameVersions = version.gameVersions == null ? new ArrayList<>() : new ArrayList<>(version.gameVersions);
		ref.loaders = version.loaders == null ? new ArrayList<>() : new ArrayList<>(version.loaders);

		ManifestEntry entry = new ManifestEntry();
		entry.kind = item.kind.manifestName();
		entry.name = item.fileName;
		entry.source = EntrySource.MODRINTH.jsonName();
		entry.path = item.relativePath;
		entry.sha1 = item.hashes.sha1();
		entry.sha512 = item.hashes.sha512();
		entry.sha256 = item.hashes.sha256();
		entry.size = item.hashes.size();
		entry.modrinth = ref;
		return entry;
	}

	private ManifestEntry buildGitHubEntry(ContentCandidate item, ModrinthModels.VersionInfo version, String repo) {
		if (version == null || version.id == null) {
			return null;
		}
		Optional<ModrinthModels.VersionFile> fileOpt = VersionResolver.usableFile(version);
		if (fileOpt.isEmpty()) {
			return null;
		}
		String[] idParts = version.id.split("-");
		if (idParts.length < 3) {
			return null;
		}
		ModrinthModels.VersionFile file = fileOpt.get();
		BundleManifest.SourceRef ref = new BundleManifest.SourceRef();
		ref.repo = repo;
		ref.releaseId = idParts[1];
		ref.assetId = idParts[2];
		ref.versionId = version.id;
		ref.versionNumber = version.versionNumber;
		ref.modVersion = item.kind == BundleKind.MOD ? ModCompatibility.readModMetadataLenient(item.file).map(ModCompatibility.ModMetadata::version).orElse(null) : null;
		ref.name = version.name != null && !version.name.isBlank() ? version.name : file.filename;
		ref.downloadUrl = file.url;
		ref.filename = file.filename;
		ref.versionType = version.versionType;
		ref.datePublished = version.datePublished;
		if (file.hashes != null) {
			ref.sha1 = validOrNull(file.hashes.sha1, 40);
			ref.sha256 = validOrNull(file.hashes.sha256, 64);
			ref.sha512 = validOrNull(file.hashes.sha512, 128);
		}
		if (ref.sha1 == null && ref.sha256 == null && ref.sha512 == null) {
			return null;
		}
		ref.size = file.size != null ? file.size : item.hashes.size();
		ref.gameVersions = version.gameVersions == null ? new ArrayList<>() : new ArrayList<>(version.gameVersions);
		ref.loaders = version.loaders == null ? new ArrayList<>() : new ArrayList<>(version.loaders);
		return baseSourceEntry(item, EntrySource.GITHUB, ref);
	}

	private ManifestEntry buildCurseForgeEntry(ContentCandidate item, ModrinthModels.VersionInfo version) {
		if (version == null || version.id == null || version.projectId == null || !version.projectId.startsWith(RemoteSources.PROJECT_CURSEFORGE_PREFIX)) {
			return null;
		}
		String modId = version.projectId.substring(RemoteSources.PROJECT_CURSEFORGE_PREFIX.length());
		String fileId = version.id.startsWith(RemoteSources.VERSION_CURSEFORGE_PREFIX) ? version.id.substring(RemoteSources.VERSION_CURSEFORGE_PREFIX.length()) : null;
		if (!modId.matches("[0-9]{1,20}") || fileId == null || !fileId.matches("[0-9]{1,20}")) {
			return null;
		}
		Optional<ModrinthModels.VersionFile> fileOpt = VersionResolver.usableFile(version);
		if (fileOpt.isEmpty()) {
			return null;
		}
		ModrinthModels.VersionFile file = fileOpt.get();
		BundleManifest.SourceRef ref = new BundleManifest.SourceRef();
		ref.modId = modId;
		ref.fileId = fileId;
		ref.versionId = version.id;
		ref.versionNumber = version.versionNumber;
		ref.modVersion = item.kind == BundleKind.MOD ? ModCompatibility.readModMetadataLenient(item.file).map(ModCompatibility.ModMetadata::version).orElse(null) : null;
		ref.name = version.name != null && !version.name.isBlank() ? version.name : file.filename;
		ref.downloadUrl = file.url;
		ref.filename = file.filename;
		ref.versionType = version.versionType;
		ref.datePublished = version.datePublished;
		if (file.hashes != null) {
			ref.sha1 = validOrNull(file.hashes.sha1, 40);
			ref.sha256 = validOrNull(file.hashes.sha256, 64);
			ref.sha512 = validOrNull(file.hashes.sha512, 128);
		}
		if (ref.sha1 == null && ref.sha256 == null && ref.sha512 == null) {
			return null;
		}
		ref.size = file.size != null ? file.size : item.hashes.size();
		ref.gameVersions = version.gameVersions == null ? new ArrayList<>() : new ArrayList<>(version.gameVersions);
		ref.loaders = version.loaders == null ? new ArrayList<>() : new ArrayList<>(version.loaders);
		return baseSourceEntry(item, EntrySource.CURSEFORGE, ref);
	}

	private static ManifestEntry baseSourceEntry(ContentCandidate item, EntrySource source, BundleManifest.SourceRef ref) {
		ManifestEntry entry = new ManifestEntry();
		entry.kind = item.kind.manifestName();
		entry.name = item.fileName;
		entry.source = source.jsonName();
		entry.path = item.relativePath;
		entry.sha1 = item.hashes.sha1();
		entry.sha512 = item.hashes.sha512();
		entry.sha256 = item.hashes.sha256();
		entry.size = item.hashes.size();
		entry.sourceRef = ref;
		return entry;
	}

	private static String validOrNull(String value, int length) {
		return HashUtils.isHex(value, length) ? value.toLowerCase(Locale.ROOT) : null;
	}

	private List<String> githubCandidateRepos(ContentCandidate item, Map<String, ModrinthModels.VersionInfo> matches, Map<String, ModrinthModels.ProjectInfo> projects, AutoUpgradeConfig config) {
		LinkedHashMap<String, String> repos = new LinkedHashMap<>();
		String modId = item.kind == BundleKind.MOD ? ModCompatibility.readModIdLenient(item.file).orElse(null) : null;
		addConfiguredRepo(repos, config, modId);
		addConfiguredRepo(repos, config, item.fileName);
		for (String repo : SourceHints.githubReposFromJar(item.file)) {
			addRepo(repos, repo);
		}
		ModrinthModels.VersionInfo matched = matches.get(item.hashes.sha1());
		if (matched != null && matched.projectId != null) {
			ModrinthModels.ProjectInfo project = projects.get(matched.projectId);
			if (project != null) {
				String urls = (project.sourceUrl == null ? "" : project.sourceUrl) + " " + (project.issuesUrl == null ? "" : project.issuesUrl);
				for (String repo : SourceHints.reposFromText(urls)) {
					addRepo(repos, repo);
				}
			}
		}
		List<String> result = new ArrayList<>(repos.values());
		return result.size() > 6 ? result.subList(0, 6) : result;
	}

	private static void addConfiguredRepo(Map<String, String> repos, AutoUpgradeConfig config, String key) {
		if (key == null || key.isBlank() || config.githubRepositories == null) {
			return;
		}
		String value = config.githubRepositories.get(key);
		if (value == null) {
			for (Map.Entry<String, String> entry : config.githubRepositories.entrySet()) {
				if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(key)) {
					value = entry.getValue();
					break;
				}
			}
		}
		SourceHints.normalizeRepo(value).ifPresent(repo -> addRepo(repos, repo));
	}

	private static void addRepo(Map<String, String> repos, String repo) {
		SourceHints.normalizeRepo(repo).ifPresent(normalized -> repos.putIfAbsent(normalized.toLowerCase(Locale.ROOT), normalized));
	}

	private static ModrinthModels.VersionFile matchingFile(ModrinthModels.VersionInfo version, String sha1) {
		if (version.files == null) {
			return null;
		}
		ModrinthModels.VersionFile fallback = null;
		for (ModrinthModels.VersionFile file : version.files) {
			if (file == null || file.hashes == null || file.hashes.sha1 == null) {
				continue;
			}
			if (!file.hashes.sha1.equalsIgnoreCase(sha1)) {
				continue;
			}
			if (Boolean.TRUE.equals(file.primary)) {
				return file;
			}
			if (fallback == null) {
				fallback = file;
			}
		}
		return fallback;
	}

	private void collectRawDirectory(String rootName, BundleKind kind, List<RawCandidate> rawItems, OperationReport report, long[] totalBytes) throws IOException, AutoUpgradeException {
		Path dir = context.gameDir().resolve(rootName);
		if (!Files.isDirectory(dir) || Files.isSymbolicLink(dir)) {
			return;
		}
		List<Path> files;
		try (Stream<Path> walk = Files.walk(dir)) {
			files = walk.filter(path -> Files.isRegularFile(path) && !Files.isSymbolicLink(path)).sorted().toList();
		}
		for (Path file : files) {
			String relative = rootName + "/" + dir.relativize(file).toString().replace('\\', '/');
			String name = file.getFileName().toString();
			if ("saves".equals(rootName) && "session.lock".equals(name)) {
				continue;
			}
			if ("config".equals(rootName) && ("autoupgrade.json".equals(relative.substring("config/".length())) || (name.contains(".autoupgrade-") && name.endsWith(".tmp")))) {
				continue;
			}
			addRaw(file, relative, kind, relative, rawItems, report, totalBytes);
		}
	}

	private void collectPackDirectory(String rootName, BundleKind kind, List<RawCandidate> rawItems, List<ContentCandidate> contentItems, OperationReport report, long[] totalBytes) throws IOException, AutoUpgradeException {
		Path dir = context.gameDir().resolve(rootName);
		if (!Files.isDirectory(dir) || Files.isSymbolicLink(dir)) {
			return;
		}
		List<Path> files;
		try (Stream<Path> walk = Files.walk(dir)) {
			files = walk.filter(path -> Files.isRegularFile(path) && !Files.isSymbolicLink(path)).sorted().toList();
		}
		for (Path file : files) {
			String relativeWithin = dir.relativize(file).toString().replace('\\', '/');
			String relative = rootName + "/" + relativeWithin;
			String name = file.getFileName().toString();
			if (name.contains(".autoupgrade-") && name.endsWith(".tmp")) {
				continue;
			}
			boolean topLevelZip = !relativeWithin.contains("/") && name.toLowerCase(Locale.ROOT).endsWith(".zip");
			if (topLevelZip) {
				try {
					PathSafety.validateRelativePath(relative);
				} catch (AutoUpgradeException e) {
					report.addNote("report.note.skipped_unsafe_path", name);
					continue;
				}
				HashUtils.Hashes hashes = HashUtils.hash(file);
				totalBytes[0] += hashes.size();
				if (totalBytes[0] > AutoUpgradeConstants.MAX_TOTAL_IMPORT_BYTES) {
					throw new AutoUpgradeException("bundle.error.too_large", "bundle content exceeds size limit");
				}
				contentItems.add(new ContentCandidate(kind, file, relative, name, hashes));
			} else {
				addRaw(file, relative, kind, relative, rawItems, report, totalBytes);
			}
		}
	}

	private void collectMods(List<RawCandidate> rawItems, List<ContentCandidate> contentItems, OperationReport report, long[] totalBytes) throws IOException, AutoUpgradeException {
		Path dir = context.gameDir().resolve("mods");
		if (!Files.isDirectory(dir) || Files.isSymbolicLink(dir)) {
			return;
		}
		List<Path> files;
		try (Stream<Path> list = Files.list(dir)) {
			files = list.filter(path -> Files.isRegularFile(path) && !Files.isSymbolicLink(path) && path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")).sorted().toList();
		}
		for (Path file : files) {
			String name = file.getFileName().toString();
			String relative = "mods/" + name;
			try {
				PathSafety.validateRelativePath(relative);
			} catch (AutoUpgradeException e) {
				report.addNote("report.note.skipped_unsafe_path", name);
				continue;
			}
			if (ModCompatibility.readModIdLenient(file).map("autoupgrade"::equals).orElse(false)) {
				report.addNote("report.note.skipped_self_mod", name);
				continue;
			}
			HashUtils.Hashes hashes = HashUtils.hash(file);
			totalBytes[0] += hashes.size();
			if (totalBytes[0] > AutoUpgradeConstants.MAX_TOTAL_IMPORT_BYTES) {
				throw new AutoUpgradeException("bundle.error.too_large", "bundle content exceeds size limit");
			}
			contentItems.add(new ContentCandidate(BundleKind.MOD, file, relative, name, hashes));
		}
	}

	private void collectSingleRawFile(Path file, String relativePath, BundleKind kind, String name, List<RawCandidate> rawItems, OperationReport report, long[] totalBytes) throws IOException, AutoUpgradeException {
		if (!Files.isRegularFile(file) || Files.isSymbolicLink(file)) {
			return;
		}
		addRaw(file, relativePath, kind, name, rawItems, report, totalBytes);
	}

	private void addRaw(Path file, String relativePath, BundleKind kind, String name, List<RawCandidate> rawItems, OperationReport report, long[] totalBytes) throws IOException, AutoUpgradeException {
		String safePath;
		try {
			safePath = PathSafety.validateRelativePath(relativePath);
		} catch (AutoUpgradeException e) {
			report.addNote("report.note.skipped_unsafe_path", relativePath);
			return;
		}
		long size = Files.size(file);
		totalBytes[0] += size;
		if (totalBytes[0] > AutoUpgradeConstants.MAX_TOTAL_IMPORT_BYTES) {
			throw new AutoUpgradeException("bundle.error.too_large", "bundle content exceeds size limit");
		}
		HashUtils.Hashes hashes = HashUtils.hash(file);
		ManifestEntry entry = new ManifestEntry();
		entry.kind = kind.manifestName();
		entry.name = name;
		entry.source = EntrySource.RAW.jsonName();
		entry.path = safePath;
		entry.sha1 = hashes.sha1();
		entry.sha512 = hashes.sha512();
		entry.size = hashes.size();
		rawItems.add(new RawCandidate(file, entry));
	}

	private static void writeFile(ZipOutputStream zip, String zipPath, Path file) throws IOException {
		zip.putNextEntry(new ZipEntry(zipPath));
		try (InputStream in = Files.newInputStream(file)) {
			in.transferTo(zip);
		}
		zip.closeEntry();
	}
}
