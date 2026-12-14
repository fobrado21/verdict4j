package io.github.fobrado21.verdict4j;

import io.github.fobrado21.verdict4j.JsonValue.JsonArray;
import io.github.fobrado21.verdict4j.JsonValue.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * JSON Pointer (RFC 6901): {@code /order/items/0/sku}. {@code ~1} stands for '/' and {@code ~0} for
 * '~' inside a key; an empty pointer means the whole document.
 */
final class JsonPointer {

    private final String text;
    private final List<String> tokens;

    private JsonPointer(String text, List<String> tokens) {
        this.text = text;
        this.tokens = tokens;
    }

    /**
     * @throws IllegalArgumentException if {@code text} isn't a valid pointer; that's the caller's
     *     mistake, not the answer's
     */
    static JsonPointer parse(String text) {
        Objects.requireNonNull(text, "pointer");
        if (text.isEmpty()) {
            return new JsonPointer(text, List.of());
        }
        if (text.charAt(0) != '/') {
            throw new IllegalArgumentException(
                    "a JSON Pointer starts with '/': did you mean \"/" + text + "\"?");
        }
        List<String> tokens = new ArrayList<>();
        for (String raw : text.substring(1).split("/", -1)) {
            tokens.add(unescape(raw, text));
        }
        return new JsonPointer(text, List.copyOf(tokens));
    }

    List<String> tokens() {
        return tokens;
    }

    @Override
    public String toString() {
        return text;
    }

    /** The array element a token points at, or null if there's none. */
    static JsonValue element(JsonArray array, String token) {
        // RFC 6901: "0" or digits without a leading zero. "-" means past the end, so nothing.
        if (token.isEmpty() || token.length() > 9 || (token.length() > 1 && token.charAt(0) == '0')) {
            return null;
        }
        for (int i = 0; i < token.length(); i++) {
            if (token.charAt(i) < '0' || token.charAt(i) > '9') {
                return null;
            }
        }
        int index = Integer.parseInt(token);
        return index < array.elements().size() ? array.elements().get(index) : null;
    }

    /** The member a token points at, or null if there's none. */
    static JsonValue member(JsonObject object, String token) {
        return object.members().get(token);
    }

    private static String unescape(String raw, String pointer) {
        if (raw.indexOf('~') < 0) {
            return raw;
        }
        StringBuilder token = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c != '~') {
                token.append(c);
                continue;
            }
            char next = i + 1 < raw.length() ? raw.charAt(i + 1) : ' ';
            if (next == '0') {
                token.append('~');
            } else if (next == '1') {
                token.append('/');
            } else {
                throw new IllegalArgumentException(
                        "in a JSON Pointer, '~' must be followed by 0 or 1 (\"" + pointer + "\")");
            }
            i++;
        }
        return token.toString();
    }
}
