package dev.sinecraft.autoupgrade.core;

import java.util.ArrayList;
import java.util.List;

final class MavenVersionRange {
	private MavenVersionRange() {
	}

	static boolean matches(String spec, String version) {
		return matches(spec, version, 0);
	}

	static boolean matchesInEra(String spec, String version, int eraMajor) {
		return matches(spec, version, eraMajor);
	}

	private static boolean matches(String spec, String version, int eraMajor) {
		if (spec == null) {
			throw new IllegalArgumentException("Version range is missing");
		}
		String trimmed = spec.trim();
		if (trimmed.isEmpty()) {
			throw new IllegalArgumentException("Version range is empty");
		}
		SemanticVersion target = SemanticVersion.parse(version);
		boolean newEra = eraMajor > 0 && target.component(0) >= eraMajor;
		if (trimmed.equals("*")) {
			return !newEra;
		}
		List<String> alternatives = splitAlternatives(trimmed);
		for (String alternative : alternatives) {
			String range = alternative.trim();
			if (range.isEmpty()) {
				throw new IllegalArgumentException("Empty alternative in version range: " + spec);
			}
			if (rangeMatches(range, target, newEra ? eraMajor : 0)) {
				return true;
			}
		}
		return false;
	}

	private static List<String> splitAlternatives(String spec) {
		List<String> alternatives = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		int i = 0;
		while (i < spec.length()) {
			char c = spec.charAt(i);
			if (c == '[' || c == '(') {
				int close = findClose(spec, i);
				if (close < 0) {
					throw new IllegalArgumentException("Unterminated version range: " + spec);
				}
				current.append(spec, i, close + 1);
				i = close + 1;
			} else if (c == ',') {
				alternatives.add(current.toString());
				current.setLength(0);
				i++;
			} else {
				current.append(c);
				i++;
			}
		}
		alternatives.add(current.toString());
		return alternatives;
	}

	private static int findClose(String spec, int openIndex) {
		for (int i = openIndex + 1; i < spec.length(); i++) {
			char c = spec.charAt(i);
			if (c == ']' || c == ')') {
				return i;
			}
			if (c == '[' || c == '(') {
				return -1;
			}
		}
		return -1;
	}

	private static boolean rangeMatches(String range, SemanticVersion target, int eraMajor) {
		char first = range.charAt(0);
		if (first != '[' && first != '(') {
			return target.compareTo(SemanticVersion.parse(range)) == 0;
		}
		char last = range.charAt(range.length() - 1);
		if (last != ']' && last != ')') {
			throw new IllegalArgumentException("Unterminated version range: " + range);
		}
		boolean lowerInclusive = first == '[';
		boolean upperInclusive = last == ']';
		String inner = range.substring(1, range.length() - 1).trim();
		String[] bounds = inner.split(",", -1);
		if (bounds.length == 1) {
			String exact = bounds[0].trim();
			if (!lowerInclusive || !upperInclusive || exact.isEmpty()) {
				throw new IllegalArgumentException("Invalid exact version range: " + range);
			}
			return target.compareTo(SemanticVersion.parse(exact)) == 0;
		}
		String lower;
		String upper;
		if (bounds.length == 2) {
			lower = bounds[0].trim();
			upper = bounds[1].trim();
		} else if (bounds.length == 3 && bounds[2].trim().isEmpty()) {
			lower = bounds[0].trim();
			upper = bounds[1].trim();
		} else {
			throw new IllegalArgumentException("Invalid version range: " + range);
		}
		if (lower.isEmpty() && upper.isEmpty()) {
			throw new IllegalArgumentException("Invalid version range: " + range);
		}
		if (eraMajor > 0) {
			if (lower.isEmpty()) {
				return false;
			}
			if (SemanticVersion.parse(lower).component(0) < eraMajor) {
				return false;
			}
		}
		if (!lower.isEmpty()) {
			int compared = target.compareTo(SemanticVersion.parse(lower));
			if (lowerInclusive ? compared < 0 : compared <= 0) {
				return false;
			}
		}
		if (!upper.isEmpty()) {
			int compared = target.compareTo(SemanticVersion.parse(upper));
			if (upperInclusive ? compared > 0 : compared >= 0) {
				return false;
			}
		}
		return true;
	}
}
