package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CaseTest {

    @Test
    void aMissingExpectedValueNamesTheCaseAndWhatItHas() {
        Case order = Case.of("order-1", "Where is order 1234?", Map.of("orderNumber", "1234"));

        IllegalArgumentException failure =
                assertThrows(IllegalArgumentException.class, () -> order.expected("status"));

        assertEquals("case \"order-1\" has no expected value \"status\"; it has [orderNumber]", failure.getMessage());
    }

    @Test
    void keepsTheOrderOfExpectedValues() {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("b", "2");
        expected.put("a", "1");

        Case only = Case.of("x", "y", expected);

        assertEquals(List.of("b", "a"), List.copyOf(only.expected().keySet()));
    }

    @Test
    void cannotBeChangedAfterwards() {
        Map<String, String> expected = new LinkedHashMap<>(Map.of("a", "1"));
        Case only = Case.of("x", "y", expected);

        expected.put("b", "2");

        assertEquals(Map.of("a", "1"), only.expected());
        assertThrows(UnsupportedOperationException.class, () -> only.expected().put("c", "3"));
    }

    @Test
    void casesWithTheSameContentAreEqual() {
        assertEquals(Case.of("a", "x", Map.of()), Case.of("a", "x", Map.of()));
        assertNotEquals(Case.of("a", "x", Map.of()), Case.of("a", "other", Map.of()));
    }

    @Test
    void rejectsMissingOrEmptyParts() {
        assertThrows(IllegalArgumentException.class, () -> Case.of("", "x", Map.of()));
        assertThrows(NullPointerException.class, () -> Case.of(null, "x", Map.of()));
        assertThrows(NullPointerException.class, () -> Case.of("a", null, Map.of()));
        assertThrows(NullPointerException.class, () -> Case.of("a", "x", null));
    }
}
