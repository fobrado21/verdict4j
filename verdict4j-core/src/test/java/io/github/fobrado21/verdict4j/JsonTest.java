package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.fobrado21.verdict4j.JsonValue.JsonArray;
import io.github.fobrado21.verdict4j.JsonValue.JsonBoolean;
import io.github.fobrado21.verdict4j.JsonValue.JsonNull;
import io.github.fobrado21.verdict4j.JsonValue.JsonNumber;
import io.github.fobrado21.verdict4j.JsonValue.JsonObject;
import io.github.fobrado21.verdict4j.JsonValue.JsonString;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class JsonTest {

    @Test
    void readsEveryKindOfValue() {
        JsonValue value = Json.parse("""
                {"s": "text", "n": -12.5e3, "t": true, "f": false, "z": null, "a": [1, "two", []], "o": {}}
                """);

        JsonObject object = (JsonObject) value;
        assertEquals(new JsonString("text"), object.members().get("s"));
        assertEquals(new JsonNumber("-12.5e3"), object.members().get("n"));
        assertEquals(JsonBoolean.TRUE, object.members().get("t"));
        assertEquals(JsonBoolean.FALSE, object.members().get("f"));
        assertEquals(JsonNull.NULL, object.members().get("z"));
        assertEquals(new JsonArray(List.of(new JsonNumber("1"), new JsonString("two"), new JsonArray(List.of()))),
                object.members().get("a"));
        assertTrue(((JsonObject) object.members().get("o")).members().isEmpty());
    }

    @Test
    void keepsKeysInTheOrderWritten() {
        JsonObject object = (JsonObject) Json.parse("{\"b\": 1, \"a\": 2, \"c\": 3}");

        assertEquals(List.of("b", "a", "c"), List.copyOf(object.members().keySet()));
    }

    @Test
    void keepsNumbersExactlyAsWritten() {
        for (String number : List.of("0", "-0", "3.50", "1e3", "1E+3", "2.5e-10", "12345678901234567890123")) {
            assertEquals(new JsonNumber(number), Json.parse(number));
        }
    }

    @Test
    void decodesEveryEscape() {
        assertEquals(new JsonString("\" \\ / \b \f \n \r \t é 😀"),
                Json.parse("\"\\\" \\\\ \\/ \\b \\f \\n \\r \\t \\u00e9 \\ud83d\\ude00\""));
    }

    @Test
    void keepsNonAsciiTextAsIs() {
        assertEquals(new JsonString("café ☕ 👋"), Json.parse("\"café ☕ 👋\""));
    }

    @Test
    void allowsOnlyJsonWhitespaceAroundValues() {
        assertEquals(new JsonNumber("1"), Json.parse(" \t\r\n1 \t\r\n"));
        assertThrows(JsonException.class, () -> Json.parse("\f1"));
        assertThrows(JsonException.class, () -> Json.parse("\u00a01"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "``                         | 1 | expected a JSON value",
        "{\"a\": 1,}                | 9 | expected a quoted key after ','",
        "[1, 2,]                    | 7 | expected a JSON value",
        "{'a': 1}                   | 2 | expected a quoted key",
        "{\"a\" 1}                  | 6 | expected ':' after the key",
        "{\"a\": 1 \"b\": 2}        | 9 | expected ',' or '}'",
        "[1 2]                      | 4 | expected ',' or ']'",
        "[1, 2}                     | 6 | expected ',' or ']'",
        "01                         | 1 | numbers can't have leading zeros",
        "-                          | 2 | expected a digit after '-'",
        "1.                         | 3 | expected a digit after '.'",
        "1e+                        | 4 | expected a digit in the exponent",
        "+1                         | 1 | expected a JSON value",
        ".5                         | 1 | expected a JSON value",
        "NaN                        | 1 | expected a JSON value",
        "tru                        | 1 | expected a JSON value",
        "True                       | 1 | expected a JSON value",
        "\"a\\x\"                   | 3 | invalid escape \\x",
        "\"\\u12G4\"                | 6 | \\u must be followed by four hex digits",
        "\"abc                      | 5 | unterminated string",
        "{\"a\": 1, \"a\": 2}       | 10 | duplicate key \"a\"",
        "{} {}                      | 4 | unexpected content after the JSON value",
        "1 // note                  | 3 | unexpected content after the JSON value"})
    void explainsWhatIsWrongAndWhere(String text, int column, String problem) {
        JsonException failure = assertThrows(JsonException.class, () -> Json.parse(text));

        assertEquals(problem, failure.getMessage());
        assertEquals(column, failure.column());
    }

    @Test
    void refusesRawControlCharactersInStrings() {
        JsonException failure = assertThrows(JsonException.class, () -> Json.parse("\"a\nb\""));

        assertEquals("control character U+000A must be escaped", failure.getMessage());
    }

    // Character.digit would also take digits from other scripts, like full-width ones.
    @Test
    void acceptsOnlyAsciiHexDigitsInEscapes() {
        assertThrows(JsonException.class, () -> Json.parse("\"\\u００e9\""));
    }

    @Test
    void countsColumnsInCharactersAsPeopleSeeThem() {
        JsonException failure = assertThrows(JsonException.class, () -> Json.parse("[\"😀\", x]"));

        assertEquals(7, failure.column());
    }

    @Test
    void saysWhenTheTextEndsTooSoon() {
        assertTrue(assertThrows(JsonException.class, () -> Json.parse("{\"a\": 1")).atEnd());
        assertTrue(assertThrows(JsonException.class, () -> Json.parse("[1, ")).atEnd());
        assertTrue(assertThrows(JsonException.class, () -> Json.parse("\"abc")).atEnd());
        assertFalse(assertThrows(JsonException.class, () -> Json.parse("[1, x]")).atEnd());
    }

    @Test
    void nestsUpToTheLimit() {
        int limit = Json.MAX_DEPTH;

        Json.parse("[".repeat(limit) + "]".repeat(limit));
        JsonException failure = assertThrows(JsonException.class,
                () -> Json.parse("[".repeat(limit + 1) + "]".repeat(limit + 1)));

        assertEquals("nested deeper than " + limit + " levels", failure.getMessage());
    }

    // RFC 8259 allows a repeated key. Where we allow it, every value is kept so a caller can tell.
    @Test
    void canKeepEveryValueOfARepeatedKey() {
        JsonObject object = (JsonObject) Json.parseAllowingRepeatedKeys("{\"a\": 1, \"b\": 2, \"a\": 3, \"a\": 4}");

        assertEquals(List.of("a", "b"), List.copyOf(object.members().keySet()));
        assertEquals(new JsonValue.JsonRepeated(List.of(new JsonNumber("1"), new JsonNumber("3"), new JsonNumber("4"))),
                object.members().get("a"));
        assertEquals(new JsonNumber("2"), object.members().get("b"));
    }

    @Test
    void refusesARepeatedKeyByDefault() {
        assertThrows(JsonException.class, () -> Json.parse("{\"a\": 1, \"a\": 2}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"[", "{\"a\":", "[{\"a\":"})
    void deepNestingFailsCleanlyInsteadOfOverflowingTheStack(String opener) {
        assertThrows(JsonException.class, () -> Json.parse(opener.repeat(100_000)));
    }
}
