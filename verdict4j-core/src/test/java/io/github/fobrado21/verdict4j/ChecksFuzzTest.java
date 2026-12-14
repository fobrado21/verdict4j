package io.github.fobrado21.verdict4j;

import static io.github.fobrado21.verdict4j.Checks.check;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/**
 * Checks read untrusted model output, so whatever the answer is, a check either passes or fails
 * with {@link CheckFailedError}. Anything else would stop a paid comparison because of one odd
 * answer.
 */
class ChecksFuzzTest {

    private static final List<String> POINTERS = List.of(
            "", "/a", "/0", "/1/a", "/-", "/00", "/99999999999999999999", "/a~1b", "/a/b/c/d/e/f");

    @Test
    void everyCheckEitherPassesOrFailsCleanly() {
        Random random = new Random(3);
        for (int i = 0; i < 5_000; i++) {
            String answer = random.nextBoolean() ? RandomJson.mutated(random)
                    : RandomJson.write(random, RandomJson.value(random));

            // Wrapping two random documents under the same key reaches the repeated-key paths.
            String repeated = "{\"a\": " + answer + ", \"a\": " + RandomJson.write(random, RandomJson.value(random)) + "}";
            passesOrFails(repeated, () -> check(repeated).isValidJson());
            passesOrFails(repeated, () -> check(repeated).hasJsonField("/a", "1"));
            passesOrFails(repeated, () -> check(repeated).hasJsonField("/a/0", "1"));

            passesOrFails(answer, () -> check(answer).isValidJson());
            passesOrFails(answer, () -> check(answer).contains("a"));
            passesOrFails(answer, () -> check(answer).containsIgnoringCase("É"));
            passesOrFails(answer, () -> check(answer).doesNotContain("\\"));
            passesOrFails(answer, () -> check(answer).matches("\\{.*\\}"));
            passesOrFails(answer, () -> check(answer).containsPattern("\\d+"));
            for (String pointer : POINTERS) {
                passesOrFails(answer, () -> check(answer).hasJsonField(pointer, "1"));
                passesOrFails(answer, () -> check(answer).hasJsonField(pointer, "true"));
            }
        }
    }

    private static void passesOrFails(String answer, Executable check) {
        try {
            check.execute();
        } catch (CheckFailedError expected) {
            // A clean failure.
        } catch (Throwable unexpected) {
            fail("threw " + unexpected + " on answer " + answer, unexpected);
        }
    }
}
