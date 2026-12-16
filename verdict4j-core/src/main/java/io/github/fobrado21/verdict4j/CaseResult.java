package io.github.fobrado21.verdict4j;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * How one case did on both versions. Made by {@link Experiment}; a class rather than a record, so
 * later versions can add to it without breaking anyone.
 */
public final class CaseResult {

    private final Case testCase;
    private final boolean scored;
    private final int runs;
    private final double baselineMean;
    private final double candidateMean;
    private final boolean varied;
    private final List<String> baselineFailures;
    private final List<String> candidateFailures;

    /**
     * @param varied whether any run on either side scored differently from the case's other runs
     */
    CaseResult(Case testCase, boolean scored, int runs, double baselineMean, double candidateMean, boolean varied,
            List<String> baselineFailures, List<String> candidateFailures) {
        this.testCase = Objects.requireNonNull(testCase, "testCase");
        this.scored = scored;
        this.runs = runs;
        this.baselineMean = baselineMean;
        this.candidateMean = candidateMean;
        this.varied = varied;
        this.baselineFailures = List.copyOf(baselineFailures);
        this.candidateFailures = List.copyOf(candidateFailures);
    }

    public Case testCase() {
        return testCase;
    }

    /**
     * How many of this case's runs passed on the baseline.
     *
     * @throws IllegalStateException for a scored comparison, whose runs don't pass or fail
     */
    public int baselinePassed() {
        return passed(baselineMean, "baseline");
    }

    /**
     * How many of this case's runs passed on the candidate.
     *
     * @throws IllegalStateException for a scored comparison, whose runs don't pass or fail
     */
    public int candidatePassed() {
        return passed(candidateMean, "candidate");
    }

    /** The baseline's average for this case: its score, or the share of its runs that passed. */
    public double baselineMean() {
        return baselineMean;
    }

    /** The candidate's average for this case: its score, or the share of its runs that passed. */
    public double candidateMean() {
        return candidateMean;
    }

    /** Why each failed baseline run failed, in run order. Empty for scores. */
    public List<String> baselineFailures() {
        return baselineFailures;
    }

    /** Why each failed candidate run failed, in run order. Empty for scores. */
    public List<String> candidateFailures() {
        return candidateFailures;
    }

    boolean varied() {
        return varied;
    }

    @Override
    public String toString() {
        if (scored) {
            return String.format(Locale.ROOT, "CaseResult[%s: baseline %.2f, candidate %.2f]",
                    testCase.id(), baselineMean, candidateMean);
        }
        return "CaseResult[" + testCase.id() + ": baseline " + baselinePassed() + " passed, candidate "
                + candidatePassed() + " passed]";
    }

    private int passed(double mean, String side) {
        if (scored) {
            throw new IllegalStateException("runs of a scored comparison don't pass or fail; use " + side + "Mean()");
        }
        return (int) Math.round(mean * runs);
    }
}
