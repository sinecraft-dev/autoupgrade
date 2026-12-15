package dev.sinecraft.autoupgrade.core;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionPredicateTest {
	@Test
	void tildeMatchesPatchRangeForMinecraftSeries() {
		VersionPredicate predicate = VersionPredicate.parse("~26.4");
		assertTrue(predicate.matches("26.4"));
		assertTrue(predicate.matches("26.4.1"));
		assertFalse(predicate.matches("26.5.0"));
		assertFalse(predicate.matches("26.3.9"));
		assertFalse(predicate.matches("26.4-rc-1"));
	}

	@Test
	void rangesAndOperatorsSupportFabricConstraints() {
		assertTrue(VersionPredicate.parse(">=26.4 <26.5").matches("26.4"));
		assertTrue(VersionPredicate.parse(">=26.4 <26.5").matches("26.4.1"));
		assertFalse(VersionPredicate.parse(">=26.4 <26.5").matches("26.5"));
		assertTrue(VersionPredicate.parse(">=26.4-").matches("26.4"));
		assertTrue(VersionPredicate.parse("26.4.x").matches("26.4"));
		assertTrue(VersionPredicate.parse("26.4.x").matches("26.4.9"));
		assertFalse(VersionPredicate.parse("26.4.x").matches("26.5"));
		assertTrue(VersionPredicate.parse("*").matches("0.0.1"));
		assertTrue(VersionPredicate.parse(">=0.20.1").matches("0.20.1"));
		assertTrue(VersionPredicate.parse(">=25").matches("25"));
		assertFalse(VersionPredicate.parse(">=26").matches("25"));
		assertTrue(VersionPredicate.parse(">= 26.4, < 26.5").matches("26.4.2"));
	}

	@Test
	void caretAndArraysWorkAsOrAndAlternatives() {
		VersionPredicate caret = VersionPredicate.parse("^0.20.1");
		assertTrue(caret.matches("0.20.9"));
		assertFalse(caret.matches("0.21.0"));
		assertTrue(VersionPredicate.parse("^1.2.3").matches("1.9.0"));
		assertFalse(VersionPredicate.parse("^1.2.3").matches("2.0.0"));
		VersionPredicate array = VersionPredicate.parse(JsonParser.parseString("[\"~26.4\", \">=27.0\"]"));
		assertTrue(array.matches("26.4"));
		assertTrue(array.matches("27.1"));
		assertFalse(array.matches("26.5"));
	}

	@Test
	void prereleaseOrderingAndEqualityAreSemantic() {
		assertEquals(0, SemanticVersion.parse("26.4").compareTo(SemanticVersion.parse("26.4.0")));
		assertTrue(SemanticVersion.parse("26.4").compareTo(SemanticVersion.parse("26.4-rc-1")) > 0);
		assertTrue(SemanticVersion.parse("26.4-pre-10").compareTo(SemanticVersion.parse("26.4-pre-2")) > 0);
		assertTrue(SemanticVersion.parse("26.4-rc-1").compareTo(SemanticVersion.parse("26.4-beta-2")) > 0);
	}

	@Test
	void invalidConstraintsAreRejected() {
		assertThrows(IllegalArgumentException.class, () -> VersionPredicate.parse(""));
		assertThrows(IllegalArgumentException.class, () -> VersionPredicate.parse(">=26.4.x"));
		assertThrows(IllegalArgumentException.class, () -> VersionPredicate.parse(">>1.0"));
		assertThrows(IllegalArgumentException.class, () -> VersionPredicate.parse("1..2"));
		assertThrows(IllegalArgumentException.class, () -> VersionPredicate.parse(JsonParser.parseString("[]")));
		assertThrows(IllegalArgumentException.class, () -> VersionPredicate.parse(JsonParser.parseString("[26.4]")));
	}
}
