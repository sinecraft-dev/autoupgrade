package dev.sinecraft.autoupgrade.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class SourceHints {
	private static final Pattern GITHUB_URL = Pattern.compile("(?i)github\\.com\\s*[/:]\\s*([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)");
	private static final Pattern REPO_PAIR = Pattern.compile("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$");
	private static final Set<String> RESERVED_OWNERS = Set.of(
		"topics", "sponsors", "features", "orgs", "settings", "marketplace", "site", "about", "pricing",
		"login", "notifications", "explore", "search", "apps", "collections", "trending", "blog", "enterprise"
	);
	private static final long MAX_METADATA_BYTES = 512L * 1024;

	private SourceHints() {
	}

	public static List<String> githubReposFromJar(Path jar) {
		if (jar == null || !Files.isRegularFile(jar)) {
			return List.of();
		}
		LinkedHashSet<String> repos = new LinkedHashSet<>();
		try (ZipFile zip = new ZipFile(jar.toFile())) {
			extractFabricContact(zip, "fabric.mod.json", "contact", repos);
			extractFabricContact(zip, "quilt.mod.json", "quilt_loader", repos);
			extractTextHints(zip, "META-INF/neoforge.mods.toml", repos);
			extractTextHints(zip, "META-INF/mods.toml", repos);
			extractTextHints(zip, "META-INF/MANIFEST.MF", repos);
			var entries = zip.entries();
			while (entries.hasMoreElements()) {
				ZipEntry entry = entries.nextElement();
				String name = entry.getName();
				if (!entry.isDirectory() && name.startsWith("META-INF/maven/") && name.endsWith("/pom.xml")) {
					String text = readEntry(zip, entry);
					if (text != null) {
						addReposFromText(text, repos);
					}
				}
			}
		} catch (IOException | RuntimeException ignored) {
		}
		return new ArrayList<>(repos);
	}

	private static void extractFabricContact(ZipFile zip, String entryName, String contactRoot, Set<String> repos) {
		ZipEntry entry = zip.getEntry(entryName);
		if (entry == null) {
			return;
		}
		String text = readEntry(zip, entry);
		if (text == null) {
			return;
		}
		try {
			JsonElement parsed = JsonParser.parseString(text);
			if (!parsed.isJsonObject()) {
				return;
			}
			JsonObject root = parsed.getAsJsonObject();
			if ("quilt_loader".equals(contactRoot)) {
				JsonElement loader = root.get("quilt_loader");
				if (loader != null && loader.isJsonObject()) {
					JsonElement contact = loader.getAsJsonObject().get("contact");
					collectStrings(contact, repos);
				}
			} else {
				collectStrings(root.get("contact"), repos);
				if (root.has("homepage")) {
					collectStrings(root.get("homepage"), repos);
				}
				if (root.has("sources")) {
					collectStrings(root.get("sources"), repos);
				}
			}
		} catch (RuntimeException ignored) {
		}
	}

	private static void collectStrings(JsonElement element, Set<String> repos) {
		if (element == null || element.isJsonNull()) {
			return;
		}
		if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
			addReposFromText(element.getAsString(), repos);
			return;
		}
		if (element.isJsonObject()) {
			for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
				collectStrings(entry.getValue(), repos);
			}
		} else if (element.isJsonArray()) {
			for (JsonElement child : element.getAsJsonArray()) {
				collectStrings(child, repos);
			}
		}
	}

	private static void extractTextHints(ZipFile zip, String entryName, Set<String> repos) {
		ZipEntry entry = zip.getEntry(entryName);
		if (entry == null) {
			return;
		}
		String text = readEntry(zip, entry);
		if (text != null) {
			addReposFromText(text, repos);
		}
	}

	private static String readEntry(ZipFile zip, ZipEntry entry) {
		if (entry.getSize() > MAX_METADATA_BYTES) {
			return null;
		}
		try (InputStream in = zip.getInputStream(entry)) {
			byte[] bytes = IoUtils.readAllBytesLimited(in, MAX_METADATA_BYTES);
			return new String(bytes, StandardCharsets.UTF_8);
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	public static List<String> reposFromText(String text) {
		LinkedHashSet<String> repos = new LinkedHashSet<>();
		addReposFromText(text, repos);
		return new ArrayList<>(repos);
	}

	private static void addReposFromText(String text, Set<String> repos) {
		if (text == null || text.isEmpty()) {
			return;
		}
		Matcher matcher = GITHUB_URL.matcher(text);
		while (matcher.find()) {
			addRepoPair(matcher.group(1), matcher.group(2), repos);
		}
	}

	public static Optional<String> normalizeRepo(String value) {
		if (value == null || value.isBlank()) {
			return Optional.empty();
		}
		String trimmed = value.trim();
		if (REPO_PAIR.matcher(trimmed).matches()) {
			LinkedHashSet<String> repos = new LinkedHashSet<>();
			String[] parts = trimmed.split("/", 2);
			addRepoPair(parts[0], parts[1], repos);
			return repos.isEmpty() ? Optional.empty() : Optional.of(repos.iterator().next());
		}
		List<String> repos = reposFromText(trimmed);
		return repos.isEmpty() ? Optional.empty() : Optional.of(repos.get(0));
	}

	private static void addRepoPair(String owner, String repo, Set<String> repos) {
		if (owner == null || repo == null) {
			return;
		}
		String cleanOwner = owner.trim();
		String cleanRepo = repo.trim();
		if (cleanRepo.endsWith(".git")) {
			cleanRepo = cleanRepo.substring(0, cleanRepo.length() - 4);
		}
		while (cleanRepo.endsWith(".") || cleanRepo.endsWith(",") || cleanRepo.endsWith(";") || cleanRepo.endsWith(")")) {
			cleanRepo = cleanRepo.substring(0, cleanRepo.length() - 1);
		}
		cleanOwner = cleanOwner.replaceAll("^[.\\-]+", "").replaceAll("[.\\-]+$", "");
		cleanRepo = cleanRepo.replaceAll("^[.\\-]+", "").replaceAll("[.\\-]+$", "");
		if (cleanOwner.isEmpty() || cleanRepo.isEmpty()) {
			return;
		}
		if (!cleanOwner.matches("[A-Za-z0-9_.-]+") || !cleanRepo.matches("[A-Za-z0-9_.-]+") || ".".equals(cleanRepo) || "..".equals(cleanRepo)) {
			return;
		}
		if (RESERVED_OWNERS.contains(cleanOwner.toLowerCase(Locale.ROOT))) {
			return;
		}
		String pair = cleanOwner + "/" + cleanRepo;
		for (String existing : repos) {
			if (existing.equalsIgnoreCase(pair)) {
				return;
			}
		}
		repos.add(pair);
	}
}
