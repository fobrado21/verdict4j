package io.github.fobrado21.verdict4j.junit;

import io.github.fobrado21.verdict4j.Case;

/**
 * Where a {@link Cases} method records a number for each run, a 1-5 judge score say, so the
 * comparison is of average scores instead of pass rates. Add it as a third parameter:
 *
 * <pre>
 * &#64;Cases("cases/support.jsonl")
 * void tone(Case c, PromptUnderTest reply, Score score) {
 *     score.record(JUDGE.score(c.input(), reply.run(c.input())));
 * }
 * </pre>
 *
 * <p>The method must still return {@code void}, like any JUnit test: one that returns its score
 * never runs (JUnit 5.10 skips it without a word, JUnit 6 warns). Higher is better; record a
 * measure where lower is better negated.
 *
 * <p>Record exactly one finite number per run. A run that records none, or two, stops the
 * comparison, and so does a failed check: in a scored run it can't count as a score.
 */
public final class Score {

    private double value;
    private boolean recorded;

    Score() {}

    /** Records this run's score. */
    public void record(double value) {
        if (recorded) {
            throw new IllegalStateException("a score was already recorded for this run; record one per run");
        }
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("a score must be a finite number, got " + value);
        }
        this.value = value;
        this.recorded = true;
    }

    double value(String method, Case testCase) {
        if (!recorded) {
            throw new IllegalStateException(method + " recorded no score for case \"" + testCase.id()
                    + "\"; call score.record(...) once in every run");
        }
        return value;
    }

    @Override
    public String toString() {
        return recorded ? "Score[" + value + "]" : "Score[not recorded]";
    }
}
