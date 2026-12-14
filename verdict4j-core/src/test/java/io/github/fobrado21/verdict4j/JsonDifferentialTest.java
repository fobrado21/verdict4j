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

    @Test
    void readsRandomValidDocumentsTheSameWay() throws IOException {
        Random random = new Random(1);
        for (int i = 0; i < 3_000; i++) {
            String text = RandomJson.write(random, RandomJson.value(random));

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
            String mutated = RandomJson.mutated(random);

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
