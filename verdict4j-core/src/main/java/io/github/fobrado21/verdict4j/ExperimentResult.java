package io.github.fobrado21.verdict4j;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * What an {@link Experiment} found: the comparison of pass rates, and how each case did.
 *
 * @param runs how many times each case ran on each version
 * @param comparison the pass rates on both sides, the interval for the change, and the verdict
 * @param cases how each case did, in the order of the case file
 */
public record ExperimentResult(int runs, Comparison comparison, List<CaseResult> cases) {

    private static final int WORST_CASES_SHOWN = 3;

    public ExperimentResult {
        Objects.requireNonNull(comparison, "comparison");
        cases = List.copyOf(cases);
    }

    /** True when no run passed on either side, which usually means the test itself is broken. */
    public boolean everyRunFailed() {
        return cases.stream().allMatch(c -> c.baselinePassed() == 0 && c.candidatePassed() == 0);
    }

    /**
     * A short plain-text summary, for a console or a log:
     *
     * <pre>
     * 40 cases, 5 runs each
     * baseline   92.0% of runs passed
     * candidate  97.0% of runs passed
     * change     +5.0 points, 95% interval +2.0 to +8.0
     * verdict    better
     * </pre>
     *
     * <p>When cases got worse, the ones that lost the most runs follow, each with the reason its
     * first failed run gave.
     */
    public String summary() {
        StringBuilder text = new StringBuilder();
        text.append(cases.size()).append(" cases, ").append(runs).append(" runs each\n");
        line(text, "baseline", percent(comparison.baselineMean()) + " of runs passed");
        line(text, "candidate", percent(comparison.candidateMean()) + " of runs passed");
        ConfidenceInterval interval = comparison.interval();
        line(text, "change", points(comparison.difference()) + " points, "
                + Math.round(interval.level() * 100) + "% interval "
                + points(interval.lower()) + " to " + points(interval.upper()));
        text.append(String.format(Locale.ROOT, "%-10s %s", "verdict", verdict(comparison.verdict())));

        List<CaseResult> worse = cases.stream()
                .filter(c -> c.candidatePassed() < c.baselinePassed())
                .sorted(Comparator.comparingInt((CaseResult c) -> c.candidatePassed() - c.baselinePassed()))
                .toList();
        for (int i = 0; i < Math.min(worse.size(), WORST_CASES_SHOWN); i++) {
            CaseResult c = worse.get(i);
            text.append('\n').append(String.format(Locale.ROOT, "%-10s %s: %d/%d -> %d/%d runs passed (%s)",
                    i == 0 ? "got worse" : "", c.testCase().id(), c.baselinePassed(), runs, c.candidatePassed(), runs,
                    c.candidateFailures().get(0)));
        }
        if (worse.size() > WORST_CASES_SHOWN) {
            text.append('\n').append(String.format(Locale.ROOT, "%-10s and %d more", "", worse.size() - WORST_CASES_SHOWN));
        }
        if (everyRunFailed() && !cases.isEmpty()) {
            CaseResult first = cases.get(0);
            text.append('\n').append(String.format(Locale.ROOT, "%-10s %s", "warning",
                    "every run failed on both sides, so the test itself is probably broken. First failure ("
                            + first.testCase().id() + "): " + first.baselineFailures().get(0)));
        }
        return text.toString();
    }

    private static void line(StringBuilder text, String label, String value) {
        text.append(String.format(Locale.ROOT, "%-10s %s", label, value)).append('\n');
    }

    private static String percent(double share) {
        return String.format(Locale.ROOT, "%.1f%%", share * 100 + 0.0);
    }

    // Adding 0.0 turns -0.0 into 0.0, so nothing prints as "-0.0".
    private static String points(double share) {
        return String.format(Locale.ROOT, "%+.1f", share * 100 + 0.0);
    }

    private static String verdict(Verdict verdict) {
        return switch (verdict) {
            case BETTER -> "better";
            case WORSE -> "worse";
            case CANT_TELL -> "can't tell yet";
        };
    }
}
