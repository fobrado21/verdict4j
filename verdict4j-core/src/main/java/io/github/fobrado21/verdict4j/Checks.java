package io.github.fobrado21.verdict4j;

/**
 * Exact checks on a model's answer.
 *
 * <pre>
 * import static io.github.fobrado21.verdict4j.Checks.check;
 *
 * check(answer)
 *     .contains(c.expected("orderNumber"))
 *     .doesNotContain("As an AI");
 * check(json).isValidJson().hasJsonField("/order/status", "shipped");
 * </pre>
 *
 * <p>A failed check throws an {@link AssertionError}, so a run of checks scores 1 if it finishes
 * and 0 at the first failure. Assertions from AssertJ, JUnit or any other library count the same
 * way, so you can mix them with these.
 *
 * <p>Mistakes in the check itself (an empty text, a bad regex, a JSON Pointer without its leading
 * {@code /}) throw {@link IllegalArgumentException} or {@link NullPointerException} instead. They
 * stop the comparison rather than quietly scoring every run 0.
 */
public final class Checks {

    private Checks() {}

    /** Starts checking an answer. */
    public static AnswerCheck check(String answer) {
        return new AnswerCheck(answer);
    }
}
