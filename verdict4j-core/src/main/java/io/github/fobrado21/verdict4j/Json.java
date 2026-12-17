package io.github.fobrado21.verdict4j;

import io.github.fobrado21.verdict4j.JsonValue.JsonArray;
import io.github.fobrado21.verdict4j.JsonValue.JsonBoolean;
import io.github.fobrado21.verdict4j.JsonValue.JsonNull;
import io.github.fobrado21.verdict4j.JsonValue.JsonNumber;
import io.github.fobrado21.verdict4j.JsonValue.JsonObject;
import io.github.fobrado21.verdict4j.JsonValue.JsonRepeated;
import io.github.fobrado21.verdict4j.JsonValue.JsonString;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A strict JSON parser (RFC 8259), so core needs no JSON library.
 *
 * <p>It accepts exactly one value with optional whitespace around it, and nothing else: no
 * comments, trailing commas, single quotes, NaN or leading zeros. Keys must be unique unless the
 * caller allows repeats. Numbers keep their text. Nesting is capped at {@link #MAX_DEPTH}, so deep input fails cleanly instead
 * of overflowing the stack. Every problem is a {@link JsonException}.
 *
 * <p>Checked against all of JSONTestSuite and against jackson-core on random documents; see the
 * tests.
 */
final class Json {

    static final int MAX_DEPTH = 512;

    private final String text;
    private final boolean allowRepeatedKeys;
    private int pos;

    private Json(String text, boolean allowRepeatedKeys) {
        this.text = text;
        this.allowRepeatedKeys = allowRepeatedKeys;
    }

    /** Parses {@code text}, refusing a key that appears twice in one object. */
    static JsonValue parse(String text) {
        return parse(text, false);
    }

    /**
     * Parses {@code text}, allowing a repeated key as RFC 8259 does. Its values are kept together in
     * a {@link JsonRepeated}, so a caller can see the ambiguity instead of a silent winner.
     */
    static JsonValue parseAllowingRepeatedKeys(String text) {
        return parse(text, true);
    }

    /**
     * {@code text} as a JSON string, which {@link #parse} reads back exactly. Control characters and
     * any surrogate that isn't half of a pair are escaped: written raw, UTF-8 would replace a lone
     * one with '?'.
     */
    static String quote(String text) {
        StringBuilder out = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (Character.isHighSurrogate(c) && i + 1 < text.length()
                            && Character.isLowSurrogate(text.charAt(i + 1))) {
                        out.append(c).append(text.charAt(++i));
                    } else if (c < 0x20 || Character.isSurrogate(c)) {
                        out.append("\\u").append(Integer.toHexString(c | 0x10000).substring(1));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    private static JsonValue parse(String text, boolean allowRepeatedKeys) {
        Json parser = new Json(Objects.requireNonNull(text, "text"), allowRepeatedKeys);
        parser.skipWhitespace();
        JsonValue value = parser.value(0);
        parser.skipWhitespace();
        if (parser.pos < text.length()) {
            throw parser.error("unexpected content after the JSON value", parser.pos);
        }
        return value;
    }

    private JsonValue value(int depth) {
        if (pos >= text.length()) {
            throw errorAtEnd("expected a JSON value");
        }
        char c = text.charAt(pos);
        switch (c) {
            case '{':
                return object(depth + 1);
            case '[':
                return array(depth + 1);
            case '"':
                return new JsonString(string());
            case 't':
                literal("true");
                return JsonBoolean.TRUE;
            case 'f':
                literal("false");
                return JsonBoolean.FALSE;
            case 'n':
                literal("null");
                return JsonNull.NULL;
            default:
                if (c == '-' || isDigit(c)) {
                    return number();
                }
                throw error("expected a JSON value", pos);
        }
    }

    private JsonObject object(int depth) {
        checkDepth(depth);
        pos++;
        Map<String, JsonValue> members = new LinkedHashMap<>();
        skipWhitespace();
        if (pos < text.length() && text.charAt(pos) == '}') {
            pos++;
            return new JsonObject(Collections.unmodifiableMap(members));
        }
        while (true) {
            skipWhitespace();
            if (pos >= text.length()) {
                throw errorAtEnd("expected a quoted key");
            }
            if (text.charAt(pos) != '"') {
                throw error(members.isEmpty() ? "expected a quoted key" : "expected a quoted key after ','", pos);
            }
            int keyStart = pos;
            String key = string();
            if (!allowRepeatedKeys && members.containsKey(key)) {
                throw error("duplicate key \"" + key + "\"", keyStart);
            }
            skipWhitespace();
            expect(':', "expected ':' after the key");
            skipWhitespace();
            members.merge(key, value(depth), Json::repeated);
            skipWhitespace();
            if (pos >= text.length()) {
                throw errorAtEnd("expected ',' or '}'");
            }
            char c = text.charAt(pos);
            if (c == '}') {
                pos++;
                return new JsonObject(Collections.unmodifiableMap(members));
            }
            if (c != ',') {
                throw error("expected ',' or '}'", pos);
            }
            pos++;
        }
    }

    private JsonArray array(int depth) {
        checkDepth(depth);
        pos++;
        List<JsonValue> elements = new ArrayList<>();
        skipWhitespace();
        if (pos < text.length() && text.charAt(pos) == ']') {
            pos++;
            return new JsonArray(List.of());
        }
        while (true) {
            skipWhitespace();
            elements.add(value(depth));
            skipWhitespace();
            if (pos >= text.length()) {
                throw errorAtEnd("expected ',' or ']'");
            }
            char c = text.charAt(pos);
            if (c == ']') {
                pos++;
                return new JsonArray(Collections.unmodifiableList(elements));
            }
            if (c != ',') {
                throw error("expected ',' or ']'", pos);
            }
            pos++;
        }
    }

    private String string() {
        pos++;
        StringBuilder value = new StringBuilder();
        while (true) {
            if (pos >= text.length()) {
                throw errorAtEnd("unterminated string");
            }
            char c = text.charAt(pos);
            if (c == '"') {
                pos++;
                return value.toString();
            }
            if (c == '\\') {
                value.append(escape());
            } else if (c < 0x20) {
                throw error(String.format("control character U+%04X must be escaped", (int) c), pos);
            } else {
                value.append(c);
                pos++;
            }
        }
    }

    private char escape() {
        int backslash = pos;
        pos++;
        if (pos >= text.length()) {
            throw errorAtEnd("unterminated string");
        }
        char c = text.charAt(pos++);
        switch (c) {
            case '"':
                return '"';
            case '\\':
                return '\\';
            case '/':
                return '/';
            case 'b':
                return '\b';
            case 'f':
                return '\f';
            case 'n':
                return '\n';
            case 'r':
                return '\r';
            case 't':
                return '\t';
            case 'u':
                int code = 0;
                for (int i = 0; i < 4; i++) {
                    if (pos >= text.length()) {
                        throw errorAtEnd("unterminated string");
                    }
                    int digit = hexValue(text.charAt(pos));
                    if (digit < 0) {
                        throw error("\\u must be followed by four hex digits", pos);
                    }
                    code = code * 16 + digit;
                    pos++;
                }
                return (char) code;
            default:
                throw error("invalid escape \\" + c, backslash);
        }
    }

    private JsonNumber number() {
        int start = pos;
        if (text.charAt(pos) == '-') {
            pos++;
        }
        if (pos >= text.length()) {
            throw errorAtEnd("expected a digit after '-'");
        }
        char first = text.charAt(pos);
        if (first == '0') {
            pos++;
            if (pos < text.length() && isDigit(text.charAt(pos))) {
                throw error("numbers can't have leading zeros", start);
            }
        } else if (isDigit(first)) {
            skipDigits();
        } else {
            throw error("expected a digit after '-'", pos);
        }
        if (pos < text.length() && text.charAt(pos) == '.') {
            pos++;
            requireDigits("expected a digit after '.'");
        }
        if (pos < text.length() && (text.charAt(pos) == 'e' || text.charAt(pos) == 'E')) {
            pos++;
            if (pos < text.length() && (text.charAt(pos) == '+' || text.charAt(pos) == '-')) {
                pos++;
            }
            requireDigits("expected a digit in the exponent");
        }
        return new JsonNumber(text.substring(start, pos));
    }

    private void requireDigits(String problem) {
        if (pos >= text.length()) {
            throw errorAtEnd(problem);
        }
        if (!isDigit(text.charAt(pos))) {
            throw error(problem, pos);
        }
        skipDigits();
    }

    private void skipDigits() {
        while (pos < text.length() && isDigit(text.charAt(pos))) {
            pos++;
        }
    }

    private void literal(String word) {
        if (text.startsWith(word, pos)) {
            pos += word.length();
            return;
        }
        boolean cutShort = word.startsWith(text.substring(pos));
        throw new JsonException("expected a JSON value", column(pos), cutShort);
    }

    private void expect(char c, String problem) {
        if (pos >= text.length()) {
            throw errorAtEnd(problem);
        }
        if (text.charAt(pos) != c) {
            throw error(problem, pos);
        }
        pos++;
    }

    private void skipWhitespace() {
        while (pos < text.length()) {
            char c = text.charAt(pos);
            if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                return;
            }
            pos++;
        }
    }

    private void checkDepth(int depth) {
        if (depth > MAX_DEPTH) {
            throw error("nested deeper than " + MAX_DEPTH + " levels", pos);
        }
    }

    private static JsonValue repeated(JsonValue earlier, JsonValue later) {
        List<JsonValue> values = new ArrayList<>();
        if (earlier instanceof JsonRepeated repeated) {
            values.addAll(repeated.values());
        } else {
            values.add(earlier);
        }
        values.add(later);
        return new JsonRepeated(List.copyOf(values));
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    // Only ASCII: Character.digit would also accept digits from other scripts.
    private static int hexValue(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        if (c >= 'A' && c <= 'F') {
            return c - 'A' + 10;
        }
        return -1;
    }

    private JsonException error(String problem, int at) {
        return new JsonException(problem, column(at), false);
    }

    private JsonException errorAtEnd(String problem) {
        return new JsonException(problem, column(text.length()), true);
    }

    private int column(int at) {
        return text.codePointCount(0, at) + 1;
    }
}
