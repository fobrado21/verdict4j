package io.github.fobrado21.verdict4j;

import static io.github.fobrado21.verdict4j.Checks.check;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ChecksTest {

    private static final String ANSWER = "Order 1234 ships today.\nThanks for waiting!";

    @Test
    void containsPassesWhenTheTextIsThere() {
        assertDoesNotThrow(() -> check(ANSWER).contains("1234").contains("ships today"));
    }

    @Test
    void containsFailsWithTheAnswerInTheMessage() {
        assertEquals("expected the answer to contain \"5678\". Answer: \"Order 1234 ships today.\\nThanks for waiting!\"",
                failure(() -> check(ANSWER).contains("5678")));
    }

    @Test
    void containsIsCaseSensitive() {
        failure(() -> check(ANSWER).contains("order 1234"));
    }

    @Test
    void containsIgnoringCaseIgnoresCase() {
        assertDoesNotThrow(() -> check(ANSWER).containsIgnoringCase("ORDER 1234 SHIPS"));
        assertEquals("expected the answer to contain \"refund\" (ignoring case). Answer: \"Order 1234 ships today.\\n"
                + "Thanks for waiting!\"", failure(() -> check(ANSWER).containsIgnoringCase("refund")));
    }

    // In Turkish, "I".toLowerCase() is a dotless ı. Checks must give the same result on every machine.
    @Test
    void containsIgnoringCaseDoesNotDependOnTheDefaultLocale() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertDoesNotThrow(() -> check("TITLE: Invoice").containsIgnoringCase("title: invoice"));
        } finally {
            Locale.setDefault(original);
        }
    }

    @Test
    void doesNotContainFailsWhenTheTextIsThere() {
        assertDoesNotThrow(() -> check(ANSWER).doesNotContain("As an AI"));
        assertEquals("expected the answer not to contain \"1234\". Answer: \"Order 1234 ships today.\\n"
                + "Thanks for waiting!\"", failure(() -> check(ANSWER).doesNotContain("1234")));
    }

    // An empty string is in every answer, so a check on it would pass or fail no matter what.
    @Test
    void refusesEmptyTextBecauseItWouldCheckNothing() {
        assertThrows(IllegalArgumentException.class, () -> check(ANSWER).contains(""));
        assertThrows(IllegalArgumentException.class, () -> check(ANSWER).containsIgnoringCase(""));
        assertThrows(IllegalArgumentException.class, () -> check(ANSWER).doesNotContain(""));
    }

    @Test
    void matchesNeedsTheWholeAnswerToMatch() {
        assertDoesNotThrow(() -> check("1234").matches("\\d{4}"));
        assertEquals("expected the whole answer to match /\\d{4}/. Answer: \"Order 1234\"",
                failure(() -> check("Order 1234").matches("\\d{4}")));
    }

    @Test
    void containsPatternLooksAnywhereInTheAnswer() {
        assertDoesNotThrow(() -> check(ANSWER).containsPattern("\\b\\d{4}\\b"));
        assertEquals("expected the answer to contain a match for /\\d{6}/. Answer: \"Order 1234 ships today.\\n"
                + "Thanks for waiting!\"", failure(() -> check(ANSWER).containsPattern("\\d{6}")));
    }

    // Answers are often several lines long, and by default '.' doesn't match a line break.
    @Test
    void aDotStopsAtLineBreaksUnlessThePatternSaysOtherwise() {
        failure(() -> check("a\nb").matches("a.b"));
        assertDoesNotThrow(() -> check("a\nb").matches(Pattern.compile("a.b", Pattern.DOTALL)));
    }

    @Test
    void aBadPatternIsTheCallersMistakeNotAFailedCheck() {
        assertThrows(PatternSyntaxException.class, () -> check(ANSWER).matches("(unclosed"));
        assertThrows(PatternSyntaxException.class, () -> check(ANSWER).containsPattern("[a-"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"a\": 1}", "[1, 2]", "\"just a string\"", "42", "true", "null", "  {}\n"})
    void isValidJsonAcceptsAnyJsonValue(String answer) {
        assertDoesNotThrow(() -> check(answer).isValidJson());
    }

    // RFC 8259 and Jackson's defaults allow a key twice, so "valid JSON" does too.
    @Test
    void isValidJsonAllowsARepeatedKey() {
        assertDoesNotThrow(() -> check("{\"a\": 1, \"a\": 2}").isValidJson());
    }

    @Test
    void isValidJsonSaysWhereTheProblemIs() {
        assertEquals("expected the answer to be valid JSON, but at column 9: expected ',' or '}'. "
                + "Answer: \"{\\\"a\\\": 1 \\\"b\\\": 2}\"", failure(() -> check("{\"a\": 1 \"b\": 2}").isValidJson()));
    }

    // Models love wrapping JSON in a markdown code block, and the user's own parser would choke on it.
    @Test
    void isValidJsonPointsOutACodeBlock() {
        String fenced = "```json\n{\"a\": 1}\n```";

        assertEquals("expected the answer to be valid JSON, but it's wrapped in a ``` code block. "
                + "Answer: \"```json\\n{\\\"a\\\": 1}\\n```\"", failure(() -> check(fenced).isValidJson()));
    }

    @Test
    void isValidJsonExplainsNestingThatIsTooDeep() {
        String deep = "[".repeat(600) + "]".repeat(600);

        assertTrue(failure(() -> check(deep).isValidJson()).contains("nested deeper than 512 levels"));
    }

    @Test
    void longAnswersAreShortenedInMessages() {
        String message = failure(() -> check("x".repeat(1_000)).contains("y"));

        assertEquals("expected the answer to contain \"y\". Answer: \"" + "x".repeat(200) + "…\" (1000 characters)",
                message);
    }

    @Test
    void aFailedCheckIsAnAssertionError() {
        AssertionError failure = assertThrows(AssertionError.class, () -> check(ANSWER).contains("5678"));

        assertInstanceOf(CheckFailedError.class, failure);
    }

    @Test
    void refusesMissingArguments() {
        assertThrows(NullPointerException.class, () -> check(null));
        assertThrows(NullPointerException.class, () -> check(ANSWER).contains(null));
        assertThrows(NullPointerException.class, () -> check(ANSWER).matches((String) null));
        assertThrows(NullPointerException.class, () -> check(ANSWER).matches((Pattern) null));
    }

    static String failure(Executable check) {
        return assertThrows(CheckFailedError.class, check).getMessage();
    }
}
