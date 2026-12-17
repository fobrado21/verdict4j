package io.github.fobrado21.verdict4j;

import io.github.fobrado21.verdict4j.JsonValue.JsonArray;
import io.github.fobrado21.verdict4j.JsonValue.JsonBoolean;
import io.github.fobrado21.verdict4j.JsonValue.JsonNull;
import io.github.fobrado21.verdict4j.JsonValue.JsonNumber;
import io.github.fobrado21.verdict4j.JsonValue.JsonObject;
import io.github.fobrado21.verdict4j.JsonValue.JsonRepeated;
import io.github.fobrado21.verdict4j.JsonValue.JsonString;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Checks on one answer, made with {@link Checks#check}. Each method returns this object, so checks
 * chain, and throws an {@link AssertionError} when the answer fails it.
 */
public final class AnswerCheck {

    private static final int EXCERPT_LENGTH = 200;
    private static final Pattern JSON_NUMBER = Pattern.compile("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?");

    private final String answer;

    AnswerCheck(String answer) {
        this.answer = Objects.requireNonNull(answer, "answer");
    }

    /** The answer contains {@code text}, matching case exactly. */
    public AnswerCheck contains(String text) {
        requireText(text);
        if (!answer.contains(text)) {
            throw fail("expected the answer to contain " + quote(text));
        }
        return this;
    }

    /** The answer contains {@code text}, in any case. Gives the same result in every locale. */
    public AnswerCheck containsIgnoringCase(String text) {
        requireText(text);
        if (!containsIgnoringCase(answer, text)) {
            throw fail("expected the answer to contain " + quote(text) + " (ignoring case)");
        }
        return this;
    }

    /** The answer doesn't contain {@code text}, matching case exactly. */
    public AnswerCheck doesNotContain(String text) {
        requireText(text);
        if (answer.contains(text)) {
            throw fail("expected the answer not to contain " + quote(text));
        }
        return this;
    }

    /**
     * The whole answer matches {@code regex}. As in Java, '.' doesn't match a line break; use
     * {@link #matches(Pattern)} with {@link Pattern#DOTALL} for answers that span lines.
     */
    public AnswerCheck matches(String regex) {
        return matches(Pattern.compile(Objects.requireNonNull(regex, "regex")));
    }

    /** The whole answer matches {@code pattern}. */
    public AnswerCheck matches(Pattern pattern) {
        Objects.requireNonNull(pattern, "pattern");
        if (!pattern.matcher(answer).matches()) {
            throw fail("expected the whole answer to match /" + pattern.pattern() + "/");
        }
        return this;
    }

    /** Some part of the answer matches {@code regex}. */
    public AnswerCheck containsPattern(String regex) {
        return containsPattern(Pattern.compile(Objects.requireNonNull(regex, "regex")));
    }

    /** Some part of the answer matches {@code pattern}. */
    public AnswerCheck containsPattern(Pattern pattern) {
        Objects.requireNonNull(pattern, "pattern");
        if (!pattern.matcher(answer).find()) {
            throw fail("expected the answer to contain a match for /" + pattern.pattern() + "/");
        }
        return this;
    }

    /**
     * The whole answer is one JSON value (RFC 8259), with only whitespace around it. A repeated key
     * is allowed, as the RFC allows it. A markdown code block around the JSON fails, because the
     * code that reads the answer in production would likely fail on it too.
     */
    public AnswerCheck isValidJson() {
        try {
            Json.parseAllowingRepeatedKeys(answer);
        } catch (JsonException e) {
            if (answer.strip().startsWith("```")) {
                throw fail("expected the answer to be valid JSON, but it's wrapped in a ``` code block");
            }
            throw fail("expected the answer to be valid JSON, but at column " + e.column() + ": " + e.getMessage());
        }
        return this;
    }

    /**
     * The answer is JSON and has {@code expected} at {@code pointer}, a JSON Pointer such as
     * {@code /order/items/0/sku}. How it compares depends on what the answer has there:
     *
     * <ul>
     *   <li>a string: the same text, exactly;
     *   <li>a number: {@code expected} is a JSON number with the same value, so 3.5 equals 3.50;
     *   <li>true or false: {@code expected} is "true" or "false";
     *   <li>null, an object or an array: never.
     * </ul>
     *
     * <p>A key repeated on the way to {@code pointer} fails, since nobody can say which value counts.
     *
     * @throws IllegalArgumentException if {@code pointer} isn't a valid JSON Pointer
     */
    public AnswerCheck hasJsonField(String pointer, String expected) {
        JsonPointer path = JsonPointer.parse(pointer);
        Objects.requireNonNull(expected, "expected");
        String what = "expected " + path + " to be " + quote(expected) + ", but ";

        JsonValue current;
        try {
            current = Json.parseAllowingRepeatedKeys(answer);
        } catch (JsonException e) {
            throw fail(what + "the answer isn't valid JSON (column " + e.column() + ": " + e.getMessage() + ")");
        }
        for (String token : path.tokens()) {
            if (current instanceof JsonObject object) {
                current = JsonPointer.member(object, token);
                if (current instanceof JsonRepeated) {
                    throw fail(what + "the answer has the key " + quote(token) + " more than once");
                }
            } else if (current instanceof JsonArray array) {
                current = JsonPointer.element(array, token);
            } else {
                current = null;
            }
            if (current == null) {
                throw fail(what + "the answer has no " + path);
            }
        }
        if (!sameValue(current, expected)) {
            throw fail(what + "it was " + describe(current));
        }
        return this;
    }

    private static boolean sameValue(JsonValue actual, String expected) {
        if (actual instanceof JsonString string) {
            return string.value().equals(expected);
        }
        if (actual instanceof JsonNumber number) {
            return JSON_NUMBER.matcher(expected).matches() && sameNumber(number.text(), expected);
        }
        if (actual instanceof JsonBoolean bool) {
            return expected.equals(String.valueOf(bool.value()));
        }
        return false;
    }

    // compareTo, not equals: 3.5 and 3.50 have different scales but the same value. compareTo only
    // rescales when both numbers have the same magnitude, so huge exponents stay cheap.
    private static boolean sameNumber(String actual, String expected) {
        try {
            return new BigDecimal(actual).compareTo(new BigDecimal(expected)) == 0;
        } catch (NumberFormatException exponentTooLarge) {
            return actual.equals(expected);
        }
    }

    private static String describe(JsonValue value) {
        if (value instanceof JsonString string) {
            return quote(string.value());
        }
        if (value instanceof JsonNumber number) {
            return number.text();
        }
        if (value instanceof JsonBoolean bool) {
            return String.valueOf(bool.value());
        }
        if (value instanceof JsonNull) {
            return "null";
        }
        return value instanceof JsonArray ? "an array" : "an object";
    }

    // Character by character, so the result doesn't depend on the default locale.
    private static boolean containsIgnoringCase(String text, String part) {
        for (int i = 0; i + part.length() <= text.length(); i++) {
            if (text.regionMatches(true, i, part, 0, part.length())) {
                return true;
            }
        }
        return false;
    }

    private static void requireText(String text) {
        Objects.requireNonNull(text, "text");
        if (text.isEmpty()) {
            throw new IllegalArgumentException("an empty text is part of every answer, so this check would decide nothing");
        }
    }

    private CheckFailedError fail(String problem) {
        return new CheckFailedError(problem + ". Answer: " + excerpt(answer));
    }

    /** The text quoted and escaped, cut to 200 characters with its length: for any message that shows an answer. */
    static String excerpt(String answer) {
        int length = answer.codePointCount(0, answer.length());
        if (length <= EXCERPT_LENGTH) {
            return quote(answer);
        }
        String start = answer.substring(0, answer.offsetByCodePoints(0, EXCERPT_LENGTH));
        return "\"" + escape(start) + "…\" (" + length + " characters)";
    }

    private static String quote(String text) {
        return "\"" + escape(text) + "\"";
    }

    private static String escape(String text) {
        StringBuilder escaped = new StringBuilder(text.length());
        for (char c : text.toCharArray()) {
            switch (c) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (c < 0x20) {
                        escaped.append(String.format("\\u%04x", (int) c));
                    } else {
                        escaped.append(c);
                    }
                }
            }
        }
        return escaped.toString();
    }
}
