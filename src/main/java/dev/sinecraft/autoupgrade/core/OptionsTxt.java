package dev.sinecraft.autoupgrade.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

public final class OptionsTxt {
	private OptionsTxt() {
	}

	public record FilterResult(String content, List<String> kept, List<String> removed, boolean malformed) {
	}

	public static String resourcePackFileName(String packId) {
		if (packId == null || !packId.startsWith("file/")) {
			return null;
		}
		String name = packId.substring("file/".length());
		return name.isBlank() ? null : name;
	}

	public static FilterResult filterResourcePacks(String content, Predicate<String> keepPackId) {
		String eol = content.contains("\r\n") ? "\r\n" : "\n";
		String[] lines = content.split("\n", -1);
		List<String> output = new ArrayList<>(lines.length);
		List<String> kept = new ArrayList<>();
		List<String> removed = new ArrayList<>();
		Set<String> keptSet = new LinkedHashSet<>();
		boolean malformed = false;
		boolean sawResourcePacks = false;

		for (String rawLine : lines) {
			String line = rawLine.endsWith("\r") ? rawLine.substring(0, rawLine.length() - 1) : rawLine;
			if (line.startsWith("resourcePacks:")) {
				sawResourcePacks = true;
				JsonArray parsed = parseStringArray(line.substring("resourcePacks:".length()));
				if (parsed == null) {
					malformed = true;
					kept.clear();
					keptSet.clear();
					output.add("resourcePacks:[]");
					continue;
				}
				kept.clear();
				keptSet.clear();
				JsonArray filtered = new JsonArray();
				for (JsonElement element : parsed) {
					String id = element.getAsString();
					if (keepPackId.test(id)) {
						filtered.add(id);
						if (keptSet.add(id)) {
							kept.add(id);
						}
					} else if (!removed.contains(id)) {
						removed.add(id);
					}
				}
				output.add("resourcePacks:" + JsonSupport.COMPACT_GSON.toJson(filtered));
			} else {
				output.add(line);
			}
		}

		if (sawResourcePacks) {
			for (int i = 0; i < output.size(); i++) {
				String line = output.get(i);
				if (!line.startsWith("incompatibleResourcePacks:")) {
					continue;
				}
				JsonArray parsed = parseStringArray(line.substring("incompatibleResourcePacks:".length()));
				if (parsed == null) {
					malformed = true;
					output.set(i, "incompatibleResourcePacks:[]");
					continue;
				}
				JsonArray filtered = new JsonArray();
				for (JsonElement element : parsed) {
					String id = element.getAsString();
					if (keptSet.contains(id)) {
						filtered.add(id);
					}
				}
				output.set(i, "incompatibleResourcePacks:" + JsonSupport.COMPACT_GSON.toJson(filtered));
			}
		}

		return new FilterResult(String.join(eol, output), List.copyOf(kept), List.copyOf(removed), malformed);
	}

	private static JsonArray parseStringArray(String json) {
		try {
			JsonElement parsed = JsonParser.parseString(json.trim());
			if (!parsed.isJsonArray()) {
				return null;
			}
			JsonArray array = parsed.getAsJsonArray();
			for (JsonElement element : array) {
				if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
					return null;
				}
			}
			return array;
		} catch (RuntimeException e) {
			return null;
		}
	}
}
