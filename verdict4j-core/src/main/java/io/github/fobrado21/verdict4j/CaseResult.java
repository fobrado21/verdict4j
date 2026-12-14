package io.github.fobrado21.verdict4j;

import java.util.List;
import java.util.Objects;

/**
 * How one case did on both versions. Made by {@link Experiment}; a class rather than a record, so
 * later versions can add to it (judge scores, say) without breaking anyone.
 */
public final class CaseResult {

    private final Case testCase;
    private final int baselinePassed;
    private final int candidatePassed;
    private final List<String> baselineFailures;
    private final List<String> candidateFailures;

    CaseResult(Case testCase, int baselinePassed, int candidatePassed, List<String> baselineFailures,
            List<String> candidateFailures) {
        this.testCase = Objects.requireNonNull(testCase, "testCase");
        this.baselinePassed = baselinePassed;
        this.candidatePassed = candidatePassed;
        this.baselineFailures = List.copyOf(baselineFailures);
        this.candidateFailures = List.copyOf(candidateFailures);
    }

    public Case testCase() {
        return testCase;
    }

    /** How many of this case's runs passed on the baseline. */
    public int baselinePassed() {
        return baselinePassed;
    }

    /** How many of this case's runs passed on the candidate. */
    public int candidatePassed() {
        return candidatePassed;
    }

    /** Why each failed baseline run failed, in run order. */
    public List<String> baselineFailures() {
        return baselineFailures;
    }

    /** Why each failed candidate run failed, in run order. */
    public List<String> candidateFailures() {
        return candidateFailures;
    }

    @Override
    public String toString() {
        return "CaseResult[" + testCase.id() + ": baseline " + baselinePassed + " passed, candidate "
                + candidatePassed + " passed]";
    }
}
