package io.github.fobrado21.verdict4j;

import io.github.fobrado21.verdict4j.JsonValue.JsonArray;
import io.github.fobrado21.verdict4j.JsonValue.JsonBoolean;
import io.github.fobrado21.verdict4j.JsonValue.JsonNull;
import io.github.fobrado21.verdict4j.JsonValue.JsonNumber;
import io.github.fobrado21.verdict4j.JsonValue.JsonObject;
import io.github.fobrado21.verdict4j.JsonValue.JsonString;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Seeded random JSON documents, valid or deliberately broken, for parser and check tests. */
final class RandomJson {

    private static final String WHITESPACE = " \t\r\n";
    private static final String MUTATIONS = "{}[],:\"\\0123456789-+.eE tfnulx\u0000\u001fé";

    private RandomJson() {}

    /** A random valid document, shallow enough to stay far from any depth limit. */
    static JsonValue value(Random random) {
        return value(random, 0);
    }

    /** Writes a value with random whitespace and random (but valid) escaping. */
    static String write(Random random, JsonValue value) {
        return write(random, value, new StringBuilder()).toString();
    }

    /** A valid document with one to three random edits, which usually break it. */
    static String mutated(Random random) {
        StringBuilder text = write(random, value(random), new StringBuilder());
        int edits = 1 + random.nextInt(3);
        for (int edit = 0; edit < edits && text.length() > 0; edit++) {
            int at = random.nextInt(text.length());
            switch (random.nextInt(3)) {
                case 0 -> text.deleteCharAt(at);
                case 1 -> text.insert(at, MUTATIONS.charAt(random.nextInt(MUTATIONS.length())));
                default -> text.setCharAt(at, MUTATIONS.charAt(random.nextInt(MUTATIONS.length())));
            }
        }
        return text.toString();
    }

    private static JsonValue value(Random random, int depth) {
        int kind = random.nextInt(depth >= 5 ? 5 : 7);
        return switch (kind) {
            case 0 -> new JsonString(string(random));
            case 1 -> new JsonNumber(number(random));
            case 2 -> random.nextBoolean() ? JsonBoolean.TRUE : JsonBoolean.FALSE;
            case 3 -> JsonNull.NULL;
            case 4 -> new JsonString("");
            case 5 -> {
                List<JsonValue> elements = new ArrayList<>();
                for (int i = random.nextInt(4); i > 0; i--) {
                    elements.add(value(random, depth + 1));
                }
                yield new JsonArray(List.copyOf(elements));
            }
            default -> {
                Map<String, JsonValue> members = new LinkedHashMap<>();
                for (int i = random.nextInt(4); i > 0; i--) {
                    members.putIfAbsent(string(random), value(random, depth + 1));
                }
                yield new JsonObject(Collections.unmodifiableMap(members));
            }
        };
    }

    private static String string(Random random) {
        String pool = "abcXYZ019 \"\\/\b\f\n\r\t\u0001\u001f\u007féñ€ 😀";
        StringBuilder text = new StringBuilder();
        for (int i = random.nextInt(8); i > 0; i--) {
            int at = random.nextInt(pool.length());
            char c = pool.charAt(at);
            if (Character.isHighSurrogate(c)) {
                text.append(c).append(pool.charAt(at + 1));
            } else if (!Character.isLowSurrogate(c)) {
                text.append(c);
            }
        }
        return text.toString();
    }

    private static String number(Random random) {
        StringBuilder number = new StringBuilder();
        if (random.nextBoolean()) {
            number.append('-');
        }
        if (random.nextInt(4) == 0) {
            number.append('0');
        } else {
            number.append(1 + random.nextInt(9));
            for (int i = random.nextInt(25); i > 0; i--) {
                number.append(random.nextInt(10));
            }
        }
        if (random.nextBoolean()) {
            number.append('.');
            for (int i = 1 + random.nextInt(10); i > 0; i--) {
                number.append(random.nextInt(10));
            }
        }
        if (random.nextBoolean()) {
            number.append(random.nextBoolean() ? 'e' : 'E');
            int sign = random.nextInt(3);
            number.append(sign == 0 ? "" : sign == 1 ? "+" : "-");
            for (int i = 1 + random.nextInt(3); i > 0; i--) {
                number.append(random.nextInt(10));
            }
        }
        return number.toString();
    }

    private static StringBuilder write(Random random, JsonValue value, StringBuilder out) {
        space(random, out);
        if (value instanceof JsonString string) {
            quote(random, string.value(), out);
        } else if (value instanceof JsonNumber number) {
            out.append(number.text());
        } else if (value instanceof JsonBoolean bool) {
            out.append(bool.value());
        } else if (value instanceof JsonNull) {
            out.append("null");
        } else if (value instanceof JsonArray array) {
            out.append('[');
            for (int i = 0; i < array.elements().size(); i++) {
                out.append(i == 0 ? "" : ",");
                write(random, array.elements().get(i), out);
            }
            space(random, out);
            out.append(']');
        } else {
            out.append('{');
            int i = 0;
            for (Map.Entry<String, JsonValue> member : ((JsonObject) value).members().entrySet()) {
                out.append(i++ == 0 ? "" : ",");
                space(random, out);
                quote(random, member.getKey(), out);
                space(random, out);
                out.append(':');
                write(random, member.getValue(), out);
            }
            space(random, out);
            out.append('}');
        }
        space(random, out);
        return out;
    }

    private static void space(Random random, StringBuilder out) {
        for (int i = random.nextInt(3); i > 0; i--) {
            out.append(WHITESPACE.charAt(random.nextInt(WHITESPACE.length())));
        }
    }

    // Escapes what must be escaped, and sometimes escapes other characters too. An emoji's two halves
    // are escaped together or not at all, as any real UTF-8 text would have them.
    private static void quote(Random random, String text, StringBuilder out) {
        out.append('"');
        text.codePoints().forEach(codePoint -> {
            if (codePoint == '"' || codePoint == '\\') {
                out.append('\\').appendCodePoint(codePoint);
            } else if (codePoint < 0x20 || random.nextInt(10) == 0) {
                for (char c : Character.toChars(codePoint)) {
                    out.append(String.format("\\u%04x", (int) c));
                }
            } else if (codePoint == '/' && random.nextBoolean()) {
                out.append("\\/");
            } else {
                out.appendCodePoint(codePoint);
            }
        });
        out.append('"');
    }
}
