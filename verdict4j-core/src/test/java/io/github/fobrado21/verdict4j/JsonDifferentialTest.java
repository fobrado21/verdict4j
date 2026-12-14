package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadFeature;
import io.github.fobrado21.verdict4j.JsonValue.JsonArray;
import io.github.fobrado21.verdict4j.JsonValue.JsonBoolean;
import io.github.fobrado21.verdict4j.JsonValue.JsonNull;
import io.github.fobrado21.verdict4j.JsonValue.JsonNumber;
import io.github.fobrado21.verdict4j.JsonValue.JsonObject;
import io.github.fobrado21.verdict4j.JsonValue.JsonString;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Compares our parser with strict jackson-core (a test-only dependency) on seeded random documents:
 * the same values, the same number text and the same key order for valid ones, and the same
 * accept/reject decision for broken ones.
 */
class JsonDifferentialTest {

    private static final JsonFactory JACKSON = JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();

    private static final String WHITESPACE = " \t\r\n";
    private static final String MUTATIONS = "{}[],:\"\\0123456789-+.eE tfnulx\u0000\u001fé";

    @Test
    void readsRandomValidDocumentsTheSameWay() throws IOException {
        Random random = new Random(1);
        for (int i = 0; i < 3_000; i++) {
            String text = write(random, value(random, 0), new StringBuilder()).toString();

            JsonValue ours = Json.parse(text);

            // toString shows key order, which equals() doesn't check.
            assertEquals(jackson(text).toString(), ours.toString(), text);
        }
    }

    @Test
    void acceptsAndRejectsBrokenDocumentsTheSameWay() throws IOException {
        Random random = new Random(2);
        int rejected = 0;
        int knownDifferences = 0;
        for (int i = 0; i < 20_000; i++) {
            StringBuilder text = write(random, value(random, 0), new StringBuilder());
            int edits = 1 + random.nextInt(3);
            for (int edit = 0; edit < edits && text.length() > 0; edit++) {
                int at = random.nextInt(text.length());
                switch (random.nextInt(3)) {
                    case 0 -> text.deleteCharAt(at);
                    case 1 -> text.insert(at, MUTATIONS.charAt(random.nextInt(MUTATIONS.length())));
                    default -> text.setCharAt(at, MUTATIONS.charAt(random.nextInt(MUTATIONS.length())));
                }
            }
            String mutated = text.toString();

            String jacksonProblem = jacksonProblem(mutated);
            boolean jacksonAccepts = jacksonProblem == null;
            boolean oursAccepts;
            try {
                JsonValue ours = Json.parse(mutated);
                oursAccepts = true;
                // A mutation can leave the document valid; then the values must match too.
                if (jacksonAccepts) {
                    assertEquals(jackson(mutated).toString(), ours.toString(), mutated);
                }
            } catch (JsonException e) {
                oursAccepts = false;
            } catch (RuntimeException | Error unexpected) {
                fail("threw " + unexpected + " on " + mutated, unexpected);
                return;
            }
            // The one known difference: Jackson refuses a broken or lone surrogate escape inside a
            // key (not inside a value). We treat keys and values alike, as in JsonConformanceTest.
            boolean knownDifference = oursAccepts && !jacksonAccepts && jacksonProblem.contains("surrogate");
            if (knownDifference) {
                knownDifferences++;
            } else {
                assertEquals(jacksonAccepts, oursAccepts, mutated + "\nJackson: " + jacksonProblem);
            }
            rejected += oursAccepts ? 0 : 1;
        }
        // Make sure the mutations broke things often enough to mean something, and that the known
        // difference stays rare.
        assertEquals(true, rejected > 10_000, "only " + rejected + " broken documents");
        assertEquals(true, knownDifferences < 100, knownDifferences + " surrogate differences");
    }

    // Random documents, shallow enough to stay far from either parser's depth limit.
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

    private static JsonValue jackson(String text) throws IOException {
        try (JsonParser parser = JACKSON.createParser(text)) {
            if (parser.nextToken() == null) {
                throw new IllegalStateException("no value");
            }
            JsonValue value = jacksonValue(parser);
            if (parser.nextToken() != null) {
                throw new IllegalStateException("content after the value");
            }
            return value;
        }
    }

    private static JsonValue jacksonValue(JsonParser parser) throws IOException {
        JsonToken token = parser.currentToken();
        switch (token) {
            case START_OBJECT -> {
                Map<String, JsonValue> members = new LinkedHashMap<>();
                while (parser.nextToken() == JsonToken.FIELD_NAME) {
                    String key = parser.currentName();
                    parser.nextToken();
                    members.put(key, jacksonValue(parser));
                }
                return new JsonObject(Collections.unmodifiableMap(members));
            }
            case START_ARRAY -> {
                List<JsonValue> elements = new ArrayList<>();
                while (parser.nextToken() != JsonToken.END_ARRAY) {
                    elements.add(jacksonValue(parser));
                }
                return new JsonArray(List.copyOf(elements));
            }
            case VALUE_STRING -> {
                return new JsonString(parser.getText());
            }
            case VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT -> {
                return new JsonNumber(parser.getText());
            }
            case VALUE_TRUE -> {
                return JsonBoolean.TRUE;
            }
            case VALUE_FALSE -> {
                return JsonBoolean.FALSE;
            }
            case VALUE_NULL -> {
                return JsonNull.NULL;
            }
            default -> throw new IllegalStateException("unexpected " + token);
        }
    }

    /** Null if Jackson accepts the text, otherwise why not. */
    private static String jacksonProblem(String text) {
        try {
            jackson(text);
            return null;
        } catch (JsonProcessingException | IllegalStateException e) {
            return String.valueOf(e.getMessage());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
