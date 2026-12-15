package dev.sinecraft.autoupgrade.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class ShaderConfigSanitizer {
	private ShaderConfigSanitizer() {
	}

	public record Result(String content, List<String> clearedKeys) {
	}

	public static Result sanitize(String content, Set<String> localShaderNames) {
		if (localShaderNames == null || localShaderNames.isEmpty()) {
			return new Result(content, List.of());
		}
		Set<String> normalized = new LinkedHashSet<>();
		for (String name : localShaderNames) {
			if (name == null) {
				continue;
			}
			String base = normalizeName(name);
			if (!base.isEmpty()) {
				normalized.add(base.toLowerCase(Locale.ROOT));
				if (base.toLowerCase(Locale.ROOT).endsWith(".zip")) {
					normalized.add(base.substring(0, base.length() - 4).toLowerCase(Locale.ROOT));
				}
			}
		}
		if (normalized.isEmpty()) {
			return new Result(content, List.of());
		}
		String eol = content.contains("\r\n") ? "\r\n" : "\n";
		String[] lines = content.split("\n", -1);
		List<String> output = new ArrayList<>(lines.length);
		List<String> cleared = new ArrayList<>();
		for (String rawLine : lines) {
			String line = rawLine.endsWith("\r") ? rawLine.substring(0, rawLine.length() - 1) : rawLine;
			int equals = line.indexOf('=');
			if (equals <= 0) {
				output.add(line);
				continue;
			}
			String key = line.substring(0, equals).trim();
			String lowerKey = key.toLowerCase(Locale.ROOT);
			if (!"shaderpack".equals(lowerKey) && !"shaderpackname".equals(lowerKey)) {
				output.add(line);
				continue;
			}
			String value = stripQuotes(line.substring(equals + 1).trim());
			String normalizedValue = normalizeName(value).toLowerCase(Locale.ROOT);
			if (!normalizedValue.isEmpty() && normalized.contains(normalizedValue)) {
				output.add(key + "=");
				cleared.add(key);
			} else {
				output.add(line);
			}
		}
		return new Result(String.join(eol, output), List.copyOf(cleared));
	}

	private static String stripQuotes(String value) {
		if (value.length() >= 2) {
			char first = value.charAt(0);
			char last = value.charAt(value.length() - 1);
			if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
				return value.substring(1, value.length() - 1).trim();
			}
		}
		return value;
	}

	private static String normalizeName(String value) {
		if (value == null) {
			return "";
		}
		String normalized = value.trim().replace('\\', '/');
		int slash = normalized.lastIndexOf('/');
		if (slash >= 0) {
			normalized = normalized.substring(slash + 1);
		}
		return normalized;
	}
}
