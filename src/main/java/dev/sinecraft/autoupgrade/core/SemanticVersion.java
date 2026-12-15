package dev.sinecraft.autoupgrade.core;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class SemanticVersion implements Comparable<SemanticVersion> {
	private final String original;
	private final int[] components;
	private final List<String> preRelease;

	private SemanticVersion(String original, int[] components, List<String> preRelease) {
		this.original = original;
		this.components = components;
		this.preRelease = preRelease;
	}

	public static SemanticVersion parse(String value) {
		if (value == null) {
			throw new IllegalArgumentException("Version is null");
		}
		String raw = value.trim();
		if (raw.isEmpty()) {
			throw new IllegalArgumentException("Version is empty");
		}
		if ((raw.startsWith("v") || raw.startsWith("V")) && raw.length() > 1 && Character.isDigit(raw.charAt(1))) {
			raw = raw.substring(1);
		}
		int plus = raw.indexOf('+');
		if (plus >= 0) {
			raw = raw.substring(0, plus);
		}
		String pre = "";
		int hyphen = raw.indexOf('-');
		if (hyphen >= 0) {
			pre = raw.substring(hyphen + 1);
			raw = raw.substring(0, hyphen);
		}
		if (raw.isEmpty()) {
			throw new IllegalArgumentException("Version has no numeric part: " + value);
		}
		String[] parts = raw.split("\\.", -1);
		int[] numbers = new int[parts.length];
		for (int i = 0; i < parts.length; i++) {
			String part = parts[i];
			if (part.isEmpty() || !part.chars().allMatch(Character::isDigit)) {
				throw new IllegalArgumentException("Invalid version component: " + value);
			}
			try {
				numbers[i] = Integer.parseInt(part);
			} catch (NumberFormatException e) {
				throw new IllegalArgumentException("Version component is too large: " + value);
			}
		}
		List<String> preParts = new ArrayList<>();
		if (!pre.isEmpty()) {
			for (String token : pre.split("[.-]")) {
				if (!token.isEmpty()) {
					preParts.add(token);
				}
			}
		}
		return new SemanticVersion(value.trim(), numbers, List.copyOf(preParts));
	}

	public boolean isPreRelease() {
		return !preRelease.isEmpty();
	}

	public int component(int index) {
		return index < components.length ? components[index] : 0;
	}

	public int specifiedComponentCount() {
		return components.length;
	}

	@Override
	public int compareTo(SemanticVersion other) {
		int length = Math.max(components.length, other.components.length);
		for (int i = 0; i < length; i++) {
			int left = component(i);
			int right = other.component(i);
			if (left != right) {
				return Integer.compare(left, right);
			}
		}
		if (preRelease.isEmpty() && other.preRelease.isEmpty()) {
			return 0;
		}
		if (preRelease.isEmpty()) {
			return 1;
		}
		if (other.preRelease.isEmpty()) {
			return -1;
		}
		int preLength = Math.max(preRelease.size(), other.preRelease.size());
		for (int i = 0; i < preLength; i++) {
			if (i >= preRelease.size()) {
				return -1;
			}
			if (i >= other.preRelease.size()) {
				return 1;
			}
			String a = preRelease.get(i);
			String b = other.preRelease.get(i);
			boolean aNumeric = isNumeric(a);
			boolean bNumeric = isNumeric(b);
			int compared;
			if (aNumeric && bNumeric) {
				compared = new BigInteger(a).compareTo(new BigInteger(b));
			} else if (aNumeric) {
				compared = -1;
			} else if (bNumeric) {
				compared = 1;
			} else {
				compared = a.compareTo(b);
			}
			if (compared != 0) {
				return compared;
			}
		}
		return 0;
	}

	private static boolean isNumeric(String token) {
		return !token.isEmpty() && token.chars().allMatch(Character::isDigit);
	}

	@Override
	public String toString() {
		return original;
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof SemanticVersion version && compareTo(version) == 0;
	}

	@Override
	public int hashCode() {
		int hash = 1;
		for (int i = 0; i < Math.max(components.length, 1); i++) {
			hash = 31 * hash + component(i);
		}
		return 31 * hash + preRelease.hashCode();
	}

	public static int compareLoose(String left, String right) {
		try {
			return parse(left).compareTo(parse(right));
		} catch (RuntimeException e) {
			return left.trim().toLowerCase(Locale.ROOT).compareTo(right.trim().toLowerCase(Locale.ROOT));
		}
	}
}
