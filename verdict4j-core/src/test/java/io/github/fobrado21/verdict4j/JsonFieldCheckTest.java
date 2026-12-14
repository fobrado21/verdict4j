package io.github.fobrado21.verdict4j;

import static io.github.fobrado21.verdict4j.Checks.check;
import static io.github.fobrado21.verdict4j.ChecksTest.failure;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * {@code hasJsonField(pointer, expected)}. The expected value is always text (that's what case
 * files hold); how it compares depends on what the answer has at that spot:
 *
 * <pre>
 * answer has   passes when
 * string       the text is exactly equal
 * number       expected is a JSON number with the same value (3.5 = 3.50 = 35e-1)
 * true/false   expected is "true" / "false"
 * null         never
 * object/array never
 * nothing      never
 * </pre>
 */
class JsonFieldCheckTest {

    private static final String ORDER = """
            {"order": {"number": "1234", "total": 3.50, "items": [{"sku": "A-1"}, {"sku": "B-2"}],
             "paid": true, "coupon": null, "count": 2, "a/b": "slash", "m~n": "tilde", "": "empty key"}}
            """;

    @ParameterizedTest(name = "{0} = {1}")
    @CsvSource(delimiter = '|', value = {
        "/order/number      | 1234",
        "/order/total       | 3.5",
        "/order/total       | 3.50",
        "/order/total       | 35e-1",
        "/order/count       | 2",
        "/order/count       | 2.0",
        "/order/paid        | true",
        "/order/items/0/sku | A-1",
        "/order/items/1/sku | B-2",
        "/order/a~1b        | slash",
        "/order/m~0n        | tilde",
        "/order/            | empty key"})
    void passesWhenTheValueMatches(String pointer, String expected) {
        assertDoesNotThrow(() -> check(ORDER).hasJsonField(pointer, expected));
    }

    @ParameterizedTest(name = "{0} = {1}")
    @CsvSource(delimiter = '|', value = {
        "/order/number | 1235      | \"1234\"",
        "/order/number | 01234     | \"1234\"",
        "/order/total  | 3.51      | 3.50",
        "/order/count  | two       | 2",
        "/order/count  | 02        | 2",
        "/order/paid   | false     | true",
        "/order/paid   | yes       | true",
        "/order/coupon | null      | null",
        "/order/items  | []        | an array",
        "/order        | {}        | an object"})
    void failsWhenTheValueDiffers(String pointer, String expected, String actual) {
        assertEquals("expected " + pointer + " to be \"" + expected + "\", but it was " + actual,
                firstLine(failure(() -> check(ORDER).hasJsonField(pointer, expected))));
    }

    // A string in the answer is compared as text, even when it looks like a number.
    @Test
    void aStringIsNeverComparedAsANumber() {
        failure(() -> check("{\"n\": \"3.50\"}").hasJsonField("/n", "3.5"));
        assertDoesNotThrow(() -> check("{\"n\": \"3.50\"}").hasJsonField("/n", "3.50"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "/order/missing      | the answer has no /order/missing",
        "/order/number/deep  | the answer has no /order/number/deep",
        "/order/items/2      | the answer has no /order/items/2",
        "/order/items/-      | the answer has no /order/items/-",
        "/order/items/01     | the answer has no /order/items/01",
        "/order/items/sku    | the answer has no /order/items/sku",
        "/order/items/99999999999999999999 | the answer has no /order/items/99999999999999999999"})
    void failsWhenThereIsNothingThere(String pointer, String problem) {
        assertEquals("expected " + pointer + " to be \"x\", but " + problem,
                firstLine(failure(() -> check(ORDER).hasJsonField(pointer, "x"))));
    }

    @Test
    void anEmptyPointerMeansTheWholeAnswer() {
        assertDoesNotThrow(() -> check("\"done\"").hasJsonField("", "done"));
        assertDoesNotThrow(() -> check("42").hasJsonField("", "42"));
    }

    @Test
    void failsWhenTheAnswerIsNotJson() {
        assertEquals("expected /order/number to be \"1234\", but the answer isn't valid JSON "
                + "(column 1: expected a JSON value)",
                firstLine(failure(() -> check("Order 1234 ships today.").hasJsonField("/order/number", "1234"))));
    }

    // With a key twice, nobody can say which value counts. Elsewhere in the answer it doesn't matter.
    @Test
    void aRepeatedKeyFailsOnlyWhenItIsOnThePath() {
        String answer = "{\"status\": \"shipped\", \"status\": \"lost\", \"id\": \"7\"}";

        assertEquals("expected /status to be \"shipped\", but the answer has the key \"status\" more than once",
                firstLine(failure(() -> check(answer).hasJsonField("/status", "shipped"))));
        assertDoesNotThrow(() -> check(answer).hasJsonField("/id", "7"));
    }

    @Test
    void anEmptyExpectedValueMatchesAnEmptyString() {
        assertDoesNotThrow(() -> check("{\"note\": \"\"}").hasJsonField("/note", ""));
    }

    // Huge exponents are valid JSON. Comparing them must neither crash nor hang.
    @Test
    void hugeNumbersAreComparedSafely() {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            failure(() -> check("{\"n\": 1e999999999}").hasJsonField("/n", "1"));
            failure(() -> check("{\"n\": 1e99999999999}").hasJsonField("/n", "1"));
            assertDoesNotThrow(() -> check("{\"n\": 1e99999999999}").hasJsonField("/n", "1e99999999999"));
            assertDoesNotThrow(() -> check("{\"n\": 1e999999999}").hasJsonField("/n", "10e999999998"));
        });
    }

    @Test
    void aPointerWithoutTheLeadingSlashIsTheCallersMistake() {
        IllegalArgumentException mistake = assertThrows(IllegalArgumentException.class,
                () -> check(ORDER).hasJsonField("order/number", "1234"));

        assertEquals("a JSON Pointer starts with '/': did you mean \"/order/number\"?", mistake.getMessage());
    }

    @Test
    void aBrokenEscapeInThePointerIsTheCallersMistake() {
        assertThrows(IllegalArgumentException.class, () -> check(ORDER).hasJsonField("/order/a~2b", "x"));
        assertThrows(IllegalArgumentException.class, () -> check(ORDER).hasJsonField("/order/a~", "x"));
    }

    // The caller's mistakes are found before the answer is read, so they can't hide behind a bad answer.
    @Test
    void theCallersMistakesAreCaughtEvenWhenTheAnswerIsNotJson() {
        assertThrows(IllegalArgumentException.class, () -> check("not json").hasJsonField("order", "x"));
        assertThrows(NullPointerException.class, () -> check("not json").hasJsonField("/order", null));
    }

    private static String firstLine(String message) {
        int answer = message.indexOf(". Answer: ");
        return answer < 0 ? message : message.substring(0, answer);
    }
}
