package io.github.fobrado21.verdict4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Runs every case several times on the baseline and on the candidate, averages each case's scores,
 * and compares the two sides. {@link Experiment} is the public way in.
 *
 * <p>Runs alternate between the sides, so a provider that slows down or changes during the session
 * affects both alike. A run that can't happen stops the whole comparison. Runs one call at a time
 * for now.
 */
final class RepeatedRuns {

    private final int runs;
    private final PairedBootstrap bootstrap;

    RepeatedRuns(int runs) {
        this(runs, new PairedBootstrap());
    }

    RepeatedRuns(int runs, PairedBootstrap bootstrap) {
        if (runs < 1) {
            throw new IllegalArgumentException("runs must be at least 1, got " + runs);
        }
        this.runs = runs;
        this.bootstrap = Objects.requireNonNull(bootstrap, "bootstrap");
    }

    <C> Comparison compare(List<C> cases, Scorer<C> baseline, Scorer<C> candidate) {
        PairedScores scores = score(cases, baseline, candidate);
        return bootstrap.compare(scores.baseline(), scores.candidate());
    }

    /** Numeric scores, for example from a judge. Any exception, AssertionError included, stops. */
    <C> PairedScores score(List<C> cases, Scorer<C> baseline, Scorer<C> candidate) {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(candidate, "candidate");
        return run(cases, numeric(baseline), numeric(candidate));
    }

    /**
     * Pass/fail runs: 1 if the body finishes, 0 at the first {@link AssertionError}, whose message
     * is kept. Any assertion library counts, and so does a Java {@code assert} inside code the body
     * calls when assertions are on (Surefire turns them on). Other exceptions stop the comparison.
     */
    <C> PairedScores passFail(List<C> cases, Scorer.Body<C> baseline, Scorer.Body<C> candidate) {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(candidate, "candidate");
        return run(cases, passFail(baseline), passFail(candidate));
    }

    private <C> PairedScores run(List<C> cases, Trial<C> baseline, Trial<C> candidate) {
        Objects.requireNonNull(cases, "cases");
        Side baselineSide = new Side(cases.size());
        Side candidateSide = new Side(cases.size());
        for (int i = 0; i < cases.size(); i++) {
            C testCase = cases.get(i);
            for (int run = 1; run <= runs; run++) {
                baselineSide.add(i, runOnce(baseline, "baseline", testCase, i, run));
                candidateSide.add(i, runOnce(candidate, "candidate", testCase, i, run));
            }
        }
        return new PairedScores(baselineSide.means(runs), candidateSide.means(runs),
                baselineSide.failures(), candidateSide.failures());
    }

    private <C> Outcome runOnce(Trial<C> trial, String side, C testCase, int index, int run) {
        String which = side + " run " + run + " of " + runs;
        String name = testCase instanceof Case c ? "\"" + c.id() + "\"" : String.valueOf(index);
        Outcome outcome;
        try {
            outcome = trial.run(testCase);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RunFailedException(which + " was interrupted for case " + name, e);
        } catch (Exception | AssertionError | StackOverflowError e) {
            // An AssertionError here comes from a numeric scorer misbehaving: turning it into a quiet 0
            // would skew the result. A stack overflow usually comes from a user's regex on a long
            // answer, e.g. (.|\n)*.
            throw new RunFailedException(which + " failed for case " + name, e);
        }
        if (!Double.isFinite(outcome.score())) {
            throw new RunFailedException(which + " for case " + name + " scored " + outcome.score(), null);
        }
        return outcome;
    }

    private static <C> Trial<C> numeric(Scorer<C> scorer) {
        return testCase -> new Outcome(scorer.score(testCase), null);
    }

    private static <C> Trial<C> passFail(Scorer.Body<C> body) {
        return testCase -> {
            try {
                body.run(testCase);
                return new Outcome(1, null);
            } catch (AssertionError failed) {
                return new Outcome(0, failed.getMessage() != null ? failed.getMessage() : failed.toString());
            }
        };
    }

    @FunctionalInterface
    private interface Trial<C> {
        Outcome run(C testCase) throws Exception;
    }

    /** One run's score, and why it failed if it did. */
    private record Outcome(double score, String failure) {}

    private static final class Side {
        private final double[] sums;
        private final List<List<String>> failures = new ArrayList<>();

        Side(int cases) {
            sums = new double[cases];
            for (int i = 0; i < cases; i++) {
                failures.add(new ArrayList<>());
            }
        }

        void add(int index, Outcome outcome) {
            sums[index] += outcome.score();
            if (outcome.failure() != null) {
                failures.get(index).add(outcome.failure());
            }
        }

        double[] means(int runs) {
            double[] means = new double[sums.length];
            for (int i = 0; i < sums.length; i++) {
                means[i] = sums[i] / runs;
            }
            return means;
        }

        List<List<String>> failures() {
            return failures.stream().map(List::copyOf).toList();
        }
    }
}
