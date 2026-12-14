package io.github.fobrado21.verdict4j;

import java.util.Objects;

/**
 * Runs one case once on one version and scores the result. Higher is better; pass/fail checks
 * score 1 or 0.
 */
@FunctionalInterface
interface Scorer<C> {

    /**
     * Throw only when the run itself couldn't happen, for example when the model call failed. That
     * stops the whole comparison. A wrong answer is a low score, not an exception.
     */
    double score(C testCase) throws Exception;

    /**
     * Turns a body of checks into a pass/fail scorer: 1 if the body finishes, 0 at the first
     * {@link AssertionError}. Any assertion library counts, and so does a Java {@code assert} inside
     * code the body calls when assertions are on (Surefire turns them on). One body is one metric:
     * the first failed check ends the run. Other exceptions still stop the comparison.
     */
    static <C> Scorer<C> passFail(Body<C> body) {
        Objects.requireNonNull(body, "body");
        return testCase -> {
            try {
                body.run(testCase);
                return 1;
            } catch (AssertionError failed) {
                return 0;
            }
        };
    }

    /** The checks for one run of one case. */
    @FunctionalInterface
    interface Body<C> {
        void run(C testCase) throws Exception;
    }
}
