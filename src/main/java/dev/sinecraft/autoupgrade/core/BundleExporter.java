package dev.sinecraft.autoupgrade.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
		if (outputZip == null) {
			throw new AutoUpgradeException("bundle.error.export_failed", "output path is missing");
		}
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
					report.addNote("report.note.modrinth_lookup_failed", "all files kept as local blobs");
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

				for (ContentCandidate item : contentItems) {
					ManifestEntry remote = buildRemoteEntry(item, matches, projects);
					if (remote != null) {
						contentEntries.add(remote);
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
					blobsToWrite.putIfAbsent(local.blob, item.file);
				}
			}

			BundleManifest manifest = new BundleManifest();
			manifest.format = AutoUpgradeConstants.BUNDLE_FORMAT;
			manifest.bundleId = UUID.randomUUID().toString();
			manifest.createdAt = started.toString();
			manifest.source = new BundleManifest.SourceInfo();
			manifest.source.minecraft = context.minecraftVersion();
			manifest.source.loader = AutoUpgradeConstants.LOADER;
			manifest.source.loaderVersion = context.loaderVersion();
			manifest.source.java = context.javaVersion();
			manifest.source.modVersion = context.modVersion();
			manifest.entries = new ArrayList<>();
			for (RawCandidate raw : rawItems) {
				manifest.entries.add(raw.entry);
			}
			manifest.entries.addAll(contentEntries);
			ManifestValidator.validate(manifest);

			int remoteCount = 0;
			int localCount = 0;
			for (ManifestEntry entry : contentEntries) {
				if (EntrySource.MODRINTH.jsonName().equals(entry.source)) {
					remoteCount++;
				} else {
					localCount++;
				}
			}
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

			report.addNote("report.note.export_remote", String.valueOf(remoteCount));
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
