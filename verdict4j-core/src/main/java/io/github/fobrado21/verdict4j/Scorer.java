package io.github.fobrado21.verdict4j;

/**
 * Runs one case once on one version and scores the result. Higher is better; pass/fail checks
 * score 1 or 0.
 */
@FunctionalInterface
interface Scorer<C> {

    /**
     * Throw only when the run itself couldn't happen, for example when the model call failed.
     * A wrong answer is a low score, not an exception.
     */
    double score(C testCase) throws Exception;
}
