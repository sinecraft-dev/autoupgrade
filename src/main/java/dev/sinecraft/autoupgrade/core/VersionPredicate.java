package dev.sinecraft.autoupgrade.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class VersionPredicate {
	private final List<Alternative> alternatives;

	private VersionPredicate(List<Alternative> alternatives) {
		this.alternatives = alternatives;
	}

	public static VersionPredicate any() {
		return new VersionPredicate(List.of(new Alternative(List.of())));
	}

	public static VersionPredicate parse(JsonElement element) {
		if (element == null || element.isJsonNull()) {
			throw new IllegalArgumentException("Version constraint is missing");
		}
		if (element.isJsonArray()) {
			JsonArray array = element.getAsJsonArray();
			if (array.isEmpty()) {
				throw new IllegalArgumentException("Version constraint array is empty");
			}
			List<Alternative> alternatives = new ArrayList<>();
			for (JsonElement child : array) {
				if (!child.isJsonPrimitive() || !child.getAsJsonPrimitive().isString()) {
					throw new IllegalArgumentException("Version constraint entries must be strings");
				}
				alternatives.addAll(parseAlternatives(child.getAsString()));
			}
			return new VersionPredicate(List.copyOf(alternatives));
		}
		if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
			throw new IllegalArgumentException("Version constraint must be a string or an array of strings");
		}
		return new VersionPredicate(parseAlternatives(element.getAsString()));
	}

	public static VersionPredicate parse(String expression) {
		return new VersionPredicate(parseAlternatives(expression));
	}

	private static List<Alternative> parseAlternatives(String expression) {
		if (expression == null || expression.isBlank()) {
			throw new IllegalArgumentException("Version constraint is blank");
		}
		List<Alternative> result = new ArrayList<>();
		for (String rawAlternative : expression.split("\\|\\|", -1)) {
			String normalized = rawAlternative.replace(',', ' ');
			normalized = normalized.replaceAll("(>=|<=|>|<|=|~|\\^)\\s+", "$1");
			String trimmed = normalized.trim();
			if (trimmed.isEmpty()) {
				throw new IllegalArgumentException("Empty alternative in version constraint: " + expression);
			}
			String[] tokens = trimmed.split("\\s+");
			List<Comparator> comparators = new ArrayList<>();
			for (String token : tokens) {
				comparators.add(parseComparator(token));
			}
			result.add(new Alternative(List.copyOf(comparators)));
		}
		if (result.isEmpty()) {
			throw new IllegalArgumentException("Version constraint is empty");
		}
		return List.copyOf(result);
	}

	private static Comparator parseComparator(String rawToken) {
		String token = rawToken.trim();
		if (token.endsWith("-") && token.length() > 2) {
			token = token.substring(0, token.length() - 1);
		}
		String operator;
		String versionPart;
		if (token.startsWith(">=") || token.startsWith("<=")) {
			operator = token.substring(0, 2);
			versionPart = token.substring(2);
		} else if (token.startsWith(">") || token.startsWith("<") || token.startsWith("=") || token.startsWith("~") || token.startsWith("^")) {
			operator = token.substring(0, 1);
			versionPart = token.substring(1);
		} else {
			operator = "";
			versionPart = token;
		}
		if (versionPart.isEmpty()) {
			throw new IllegalArgumentException("Version is missing after operator: " + rawToken);
		}
		if (versionPart.startsWith("v") || versionPart.startsWith("V")) {
			if (versionPart.length() > 1 && Character.isDigit(versionPart.charAt(1))) {
				versionPart = versionPart.substring(1);
			}
		}
		if ("*".equals(versionPart) || "x".equalsIgnoreCase(versionPart)) {
			if (operator.isEmpty() || "=".equals(operator)) {
				return new AnyComparator();
			}
			throw new IllegalArgumentException("Wildcard cannot be combined with operator: " + rawToken);
		}
		String core = versionPart;
		int plus = core.indexOf('+');
		if (plus >= 0) {
			core = core.substring(0, plus);
		}
		int hyphen = core.indexOf('-');
		if (hyphen >= 0) {
			core = core.substring(0, hyphen);
		}
		String[] segments = core.split("\\.", -1);
		int wildcardAt = -1;
		for (int i = 0; i < segments.length; i++) {
			String segment = segments[i].toLowerCase(Locale.ROOT);
			if ("x".equals(segment) || "*".equals(segment)) {
				wildcardAt = i;
				break;
			}
		}
		if (wildcardAt >= 0) {
			if (!operator.isEmpty() && !"=".equals(operator)) {
				throw new IllegalArgumentException("Wildcard only supports exact prefix matching: " + rawToken);
			}
			for (int i = wildcardAt; i < segments.length; i++) {
				String segment = segments[i].toLowerCase(Locale.ROOT);
				if (!"x".equals(segment) && !"*".equals(segment)) {
					throw new IllegalArgumentException("Invalid wildcard position: " + rawToken);
				}
			}
			int[] prefix = new int[wildcardAt];
			for (int i = 0; i < wildcardAt; i++) {
				prefix[i] = parseNumber(segments[i], rawToken);
			}
			return new WildcardComparator(prefix);
		}
		SemanticVersion version;
		try {
			version = SemanticVersion.parse(versionPart);
		} catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("Invalid version constraint '" + rawToken + "': " + e.getMessage());
		}
		return switch (operator) {
			case "" -> new ExactComparator(version);
			case "=" -> new ExactComparator(version);
			case ">" -> new GreaterComparator(version, false);
			case ">=" -> new GreaterComparator(version, true);
			case "<" -> new LessComparator(version, false);
			case "<=" -> new LessComparator(version, true);
			case "~" -> new RangeComparator(version, tildeUpper(version));
			case "^" -> new RangeComparator(version, caretUpper(version));
			default -> throw new IllegalArgumentException("Unsupported operator: " + operator);
		};
	}

	private static int parseNumber(String part, String token) {
		if (part.isEmpty() || !part.chars().allMatch(Character::isDigit)) {
			throw new IllegalArgumentException("Invalid wildcard prefix: " + token);
		}
		try {
			return Integer.parseInt(part);
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException("Version component too large: " + token);
		}
	}

	private static SemanticVersion tildeUpper(SemanticVersion lower) {
		int major = lower.component(0);
		if (lower.specifiedComponentCount() <= 1) {
			return numeric(major + 1, 0, 0);
		}
		return numeric(major, lower.component(1) + 1, 0);
	}

	private static SemanticVersion caretUpper(SemanticVersion lower) {
		int major = lower.component(0);
		int minor = lower.component(1);
		int patch = lower.component(2);
		if (major > 0) {
			return numeric(major + 1, 0, 0);
		}
		if (lower.specifiedComponentCount() >= 2 && minor > 0) {
			return numeric(0, minor + 1, 0);
		}
		if (lower.specifiedComponentCount() <= 1) {
			return numeric(1, 0, 0);
		}
		if (lower.specifiedComponentCount() >= 3) {
			return numeric(0, 0, patch + 1);
		}
		return numeric(0, 1, 0);
	}

	private static SemanticVersion numeric(int major, int minor, int patch) {
		return SemanticVersion.parse(major + "." + minor + "." + patch);
	}

	public boolean matches(String version) {
		SemanticVersion parsed = SemanticVersion.parse(version);
		for (Alternative alternative : alternatives) {
			if (alternative.test(parsed)) {
				return true;
			}
		}
		return false;
	}

	@Override
	public String toString() {
		return alternatives.toString();
	}

	private record Alternative(List<Comparator> comparators) {
		boolean test(SemanticVersion version) {
			for (Comparator comparator : comparators) {
				if (!comparator.test(version)) {
					return false;
				}
			}
			return true;
		}
	}

	private interface Comparator {
		boolean test(SemanticVersion version);
	}

	private record AnyComparator() implements Comparator {
		@Override
		public boolean test(SemanticVersion version) {
			return true;
		}
	}

	private record ExactComparator(SemanticVersion expected) implements Comparator {
		@Override
		public boolean test(SemanticVersion version) {
			return version.compareTo(expected) == 0;
		}
	}

	private record GreaterComparator(SemanticVersion bound, boolean inclusive) implements Comparator {
		@Override
		public boolean test(SemanticVersion version) {
			int compared = version.compareTo(bound);
			return inclusive ? compared >= 0 : compared > 0;
		}
	}

	private record LessComparator(SemanticVersion bound, boolean inclusive) implements Comparator {
		@Override
		public boolean test(SemanticVersion version) {
			int compared = version.compareTo(bound);
			return inclusive ? compared <= 0 : compared < 0;
		}
	}

	private record RangeComparator(SemanticVersion lower, SemanticVersion upperExclusive) implements Comparator {
		@Override
		public boolean test(SemanticVersion version) {
			return version.compareTo(lower) >= 0 && version.compareTo(upperExclusive) < 0;
		}
	}

	private record WildcardComparator(int[] prefix) implements Comparator {
		@Override
		public boolean test(SemanticVersion version) {
			for (int i = 0; i < prefix.length; i++) {
				if (version.component(i) != prefix[i]) {
					return false;
				}
			}
			return true;
		}
	}
}
