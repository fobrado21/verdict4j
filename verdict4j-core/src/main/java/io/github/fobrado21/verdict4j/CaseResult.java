package io.github.fobrado21.verdict4j;

import java.util.List;
import java.util.Objects;

/**
 * How one case did on both versions.
 *
 * @param testCase the case
 * @param baselinePassed how many of its runs passed on the baseline
 * @param candidatePassed how many of its runs passed on the candidate
 * @param baselineFailures why each failed baseline run failed, in run order
 * @param candidateFailures why each failed candidate run failed, in run order
 */
public record CaseResult(
        Case testCase,
        int baselinePassed,
        int candidatePassed,
        List<String> baselineFailures,
        List<String> candidateFailures) {

    public CaseResult {
        Objects.requireNonNull(testCase, "testCase");
        baselineFailures = List.copyOf(baselineFailures);
        candidateFailures = List.copyOf(candidateFailures);
    }
}
