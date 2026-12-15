package dev.sinecraft.autoupgrade.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

final class ModsToml {
	private ModsToml() {
	}

	record ModEntry(String modId, String version) {
	}

	record Dependency(String modId, String type, String mandatory, String versionRange, String side) {
		boolean isRequired() {
			if (type != null && !type.isBlank()) {
				return "required".equalsIgnoreCase(type.trim());
			}
			return mandatory != null && "true".equalsIgnoreCase(mandatory.trim());
		}
	}

	record Parsed(List<ModEntry> mods, Map<String, List<Dependency>> dependencies) {
		Optional<ModEntry> primaryMod() {
			for (ModEntry mod : mods) {
				if (mod.modId() != null && !mod.modId().isBlank()) {
					return Optional.of(mod);
				}
			}
			return Optional.empty();
		}

		List<Dependency> requiredDependencies(String modId) {
			if (modId == null) {
				return List.of();
			}
			for (Map.Entry<String, List<Dependency>> entry : dependencies.entrySet()) {
				if (entry.getKey().equalsIgnoreCase(modId)) {
					List<Dependency> required = new ArrayList<>();
					for (Dependency dependency : entry.getValue()) {
						if (dependency.isRequired()) {
							required.add(dependency);
						}
					}
					return List.copyOf(required);
				}
			}
			return List.of();
		}
	}

	private enum Section {
		OTHER,
		MODS,
		DEPENDENCY
	}

	static Parsed parse(String text) {
		if (text == null) {
			throw new IllegalArgumentException("TOML content is missing");
		}
		List<ModEntry> mods = new ArrayList<>();
		Map<String, List<Dependency>> dependencies = new LinkedHashMap<>();
		Section section = Section.OTHER;
		Map<String, String> table = null;
		String dependencyKey = null;
		String multilineDelimiter = null;
		String[] lines = text.split("\\r?\\n", -1);
		for (int index = 0; index < lines.length; index++) {
			String raw = lines[index];
			if (index == 0 && !raw.isEmpty() && raw.charAt(0) == '\uFEFF') {
				raw = raw.substring(1);
			}
			if (multilineDelimiter != null) {
				if (raw.contains(multilineDelimiter)) {
					multilineDelimiter = null;
				}
				continue;
			}
			String line = raw.trim();
			if (line.isEmpty() || line.startsWith("#")) {
				continue;
			}
			if (line.startsWith("[[")) {
				flush(section, table, dependencyKey, mods, dependencies);
				int close = line.indexOf("]]");
				if (close < 0) {
					throw error(index, "unterminated array table header");
				}
				String header = line.substring(2, close).trim();
				if (header.isEmpty()) {
					throw error(index, "empty table header");
				}
				if (header.equals("mods")) {
					section = Section.MODS;
					table = new LinkedHashMap<>();
					dependencyKey = null;
				} else if (header.startsWith("dependencies.")) {
					section = Section.DEPENDENCY;
					table = new LinkedHashMap<>();
					dependencyKey = unquote(header.substring("dependencies.".length()).trim());
					if (dependencyKey.isEmpty()) {
						throw error(index, "empty dependency table key");
					}
				} else {
					section = Section.OTHER;
					table = null;
					dependencyKey = null;
				}
				continue;
			}
			if (line.startsWith("[")) {
				flush(section, table, dependencyKey, mods, dependencies);
				section = Section.OTHER;
				table = null;
				dependencyKey = null;
				continue;
			}
			int equals = findEquals(line);
			if (equals < 0) {
				throw error(index, "expected key = value");
			}
			String key = unquote(line.substring(0, equals).trim());
			if (key.isEmpty()) {
				throw error(index, "empty key");
			}
			String valuePart = line.substring(equals + 1).trim();
			if (valuePart.isEmpty()) {
				throw error(index, "missing value for key " + key);
			}
			String value;
			if (valuePart.startsWith("\"\"\"")) {
				String rest = valuePart.substring(3);
				int end = rest.indexOf("\"\"\"");
				if (end >= 0) {
					value = decodeBasicString(rest.substring(0, end), index);
				} else {
					value = "";
					multilineDelimiter = "\"\"\"";
				}
			} else if (valuePart.startsWith("'''")) {
				String rest = valuePart.substring(3);
				int end = rest.indexOf("'''");
				if (end >= 0) {
					value = rest.substring(0, end);
				} else {
					value = "";
					multilineDelimiter = "'''";
				}
			} else if (valuePart.startsWith("\"")) {
				value = parseBasicString(valuePart, index);
			} else if (valuePart.startsWith("'")) {
				value = parseLiteralString(valuePart, index);
			} else {
				int hash = valuePart.indexOf('#');
				value = (hash >= 0 ? valuePart.substring(0, hash) : valuePart).trim();
				if (value.isEmpty()) {
					throw error(index, "missing value for key " + key);
				}
			}
			if (section == Section.MODS || section == Section.DEPENDENCY) {
				table.put(key, value);
			}
		}
		flush(section, table, dependencyKey, mods, dependencies);
		return new Parsed(List.copyOf(mods), copyDependencies(dependencies));
	}

	private static Map<String, List<Dependency>> copyDependencies(Map<String, List<Dependency>> dependencies) {
		Map<String, List<Dependency>> copy = new LinkedHashMap<>();
		for (Map.Entry<String, List<Dependency>> entry : dependencies.entrySet()) {
			copy.put(entry.getKey(), List.copyOf(entry.getValue()));
		}
		return Map.copyOf(copy);
	}

	private static void flush(Section section, Map<String, String> table, String dependencyKey, List<ModEntry> mods, Map<String, List<Dependency>> dependencies) {
		if (table == null) {
			return;
		}
		if (section == Section.MODS) {
			mods.add(new ModEntry(table.get("modId"), table.get("version")));
		} else if (section == Section.DEPENDENCY && dependencyKey != null) {
			Dependency dependency = new Dependency(
				table.get("modId"),
				table.get("type"),
				table.get("mandatory"),
				table.get("versionRange"),
				table.get("side")
			);
			dependencies.computeIfAbsent(dependencyKey, ignored -> new ArrayList<>()).add(dependency);
		}
	}

	private static int findEquals(String line) {
		boolean inBasic = false;
		boolean inLiteral = false;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (inBasic) {
				if (c == '\\') {
					i++;
				} else if (c == '"') {
					inBasic = false;
				}
			} else if (inLiteral) {
				if (c == '\'') {
					inLiteral = false;
				}
			} else if (c == '"') {
				inBasic = true;
			} else if (c == '\'') {
				inLiteral = true;
			} else if (c == '=') {
				return i;
			}
		}
		return -1;
	}

	private static String unquote(String value) {
		if (value.length() >= 2) {
			char first = value.charAt(0);
			char last = value.charAt(value.length() - 1);
			if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
				return value.substring(1, value.length() - 1);
			}
		}
		return value;
	}

	private static String parseBasicString(String valuePart, int line) {
		StringBuilder out = new StringBuilder();
		int i = 1;
		while (i < valuePart.length()) {
			char c = valuePart.charAt(i);
			if (c == '"') {
				checkTrailing(valuePart, i + 1, line);
				return out.toString();
			}
			if (c == '\\') {
				i = decodeEscape(valuePart, i, out, line);
			} else {
				out.append(c);
				i++;
			}
		}
		throw error(line, "unterminated string");
	}

	private static String parseLiteralString(String valuePart, int line) {
		int end = valuePart.indexOf('\'', 1);
		if (end < 0) {
			throw error(line, "unterminated literal string");
		}
		checkTrailing(valuePart, end + 1, line);
		return valuePart.substring(1, end);
	}

	private static String decodeBasicString(String content, int line) {
		StringBuilder out = new StringBuilder();
		int i = 0;
		while (i < content.length()) {
			char c = content.charAt(i);
			if (c == '\\') {
				i = decodeEscape(content, i, out, line);
			} else {
				out.append(c);
				i++;
			}
		}
		return out.toString();
	}

	private static int decodeEscape(String text, int slashIndex, StringBuilder out, int line) {
		if (slashIndex + 1 >= text.length()) {
			throw error(line, "unterminated escape sequence");
		}
		char escape = text.charAt(slashIndex + 1);
		switch (escape) {
			case '"' -> {
				out.append('"');
				return slashIndex + 2;
			}
			case '\\' -> {
				out.append('\\');
				return slashIndex + 2;
			}
			case 'n' -> {
				out.append('\n');
				return slashIndex + 2;
			}
			case 'r' -> {
				out.append('\r');
				return slashIndex + 2;
			}
			case 't' -> {
				out.append('\t');
				return slashIndex + 2;
			}
			case 'b' -> {
				out.append('\b');
				return slashIndex + 2;
			}
			case 'f' -> {
				out.append('\f');
				return slashIndex + 2;
			}
			case 'u' -> {
				return decodeUnicode(text, slashIndex, out, line, 4);
			}
			case 'U' -> {
				return decodeUnicode(text, slashIndex, out, line, 8);
			}
			default -> {
				out.append(escape);
				return slashIndex + 2;
			}
		}
	}

	private static int decodeUnicode(String text, int slashIndex, StringBuilder out, int line, int digits) {
		int start = slashIndex + 2;
		int end = start + digits;
		if (end > text.length()) {
			throw error(line, "invalid unicode escape");
		}
		String hex = text.substring(start, end);
		try {
			out.appendCodePoint(Integer.parseInt(hex, 16));
		} catch (IllegalArgumentException e) {
			throw error(line, "invalid unicode escape");
		}
		return end;
	}

	private static void checkTrailing(String valuePart, int index, int line) {
		String trailing = valuePart.substring(index).trim();
		if (!trailing.isEmpty() && !trailing.startsWith("#")) {
			throw error(line, "unexpected content after string value");
		}
	}

	private static IllegalArgumentException error(int line, String message) {
		return new IllegalArgumentException("line " + (line + 1) + ": " + message);
	}
}
