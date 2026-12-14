package io.github.fobrado21.verdict4j;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * One input to try on both versions, with the values a good answer should contain.
 *
 * <p>Usually read from a case file with {@link CaseFile}. Created through {@link #of} rather than
 * a constructor, so fields can be added later without breaking code.
 */
public final class Case {

    private final String id;
    private final String input;
    private final Map<String, String> expected;

    private Case(String id, String input, Map<String, String> expected) {
        this.id = id;
        this.input = input;
        this.expected = expected;
    }

    /**
     * @param id a name that stays the same when the file changes, so results can be matched up
     * @param input what gets sent to the model
     * @param expected named values a good answer should match; numbers and booleans as written
     */
    public static Case of(String id, String input, Map<String, String> expected) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(expected, "expected");
        if (id.isEmpty()) {
            throw new IllegalArgumentException("id can't be empty");
        }
        Map<String, String> copy = new LinkedHashMap<>();
        expected.forEach((name, value) -> copy.put(
                Objects.requireNonNull(name, "expected name"), Objects.requireNonNull(value, "expected value")));
        return new Case(id, input, Collections.unmodifiableMap(copy));
    }

    public String id() {
        return id;
    }

    public String input() {
        return input;
    }

    /** All expected values, in the order they were given. */
    public Map<String, String> expected() {
        return expected;
    }

    /**
     * One expected value.
     *
     * @throws IllegalArgumentException if this case has no value with that name
     */
    public String expected(String name) {
        String value = expected.get(name);
        if (value == null) {
            throw new IllegalArgumentException("case \"" + id + "\" has no expected value \"" + name
                    + "\"; it has " + expected.keySet());
        }
        return value;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Case that
                && id.equals(that.id)
                && input.equals(that.input)
                && expected.equals(that.expected);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, input, expected);
    }

    @Override
    public String toString() {
        return "Case[id=" + id + ", input=" + input + ", expected=" + expected + "]";
    }
}
