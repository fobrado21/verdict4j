package io.github.fobrado21.verdict4j;

/**
 * Runs one case once on one version and scores the result. Higher is better. For pass/fail checks,
 * see {@link Body} and {@link RepeatedRuns#passFail}.
 */
@FunctionalInterface
interface Scorer<C> {

    /**
     * Throw only when the run itself couldn't happen, for example when the model call failed. That
     * stops the whole comparison. A wrong answer is a low score, not an exception.
     */
    double score(C testCase) throws Exception;

    /** The checks for one run of one case: it passes if it finishes, fails at the first AssertionError. */
    @FunctionalInterface
    interface Body<C> {
        void run(C testCase) throws Exception;
    }
}
