package io.github.fobrado21.verdict4j;

import java.util.List;
import java.util.Objects;

/**
 * Runs every case several times on the baseline and on the candidate, averages each case's scores,
 * and compares the two sides.
 *
 * <p>Runs alternate between the sides, so a provider that slows down or changes during the session
 * affects both alike. Any failed run stops the whole comparison. Runs one call at a time for now.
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

    <C> PairedScores score(List<C> cases, Scorer<C> baseline, Scorer<C> candidate) {
        Objects.requireNonNull(cases, "cases");
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(candidate, "candidate");

        double[] baselineScores = new double[cases.size()];
        double[] candidateScores = new double[cases.size()];
        for (int i = 0; i < cases.size(); i++) {
            C testCase = cases.get(i);
            double baselineSum = 0;
            double candidateSum = 0;
            for (int run = 1; run <= runs; run++) {
                baselineSum += runOnce(baseline, "baseline", testCase, i, run);
                candidateSum += runOnce(candidate, "candidate", testCase, i, run);
            }
            baselineScores[i] = baselineSum / runs;
            candidateScores[i] = candidateSum / runs;
        }
        return new PairedScores(baselineScores, candidateScores);
    }

    private <C> double runOnce(Scorer<C> scorer, String side, C testCase, int index, int run) {
        String which = side + " run " + run + " of " + runs;
        double score;
        try {
            score = scorer.score(testCase);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RunFailedException(which + " was interrupted for case " + index, e);
        } catch (Exception | AssertionError | StackOverflowError e) {
            // An AssertionError only means a failed run inside Scorer.passFail. Here it would be a
            // numeric scorer misbehaving, and turning that into a quiet 0 would skew the result.
            // A stack overflow usually comes from a user's regex on a long answer, e.g. (.|\n)*.
            throw new RunFailedException(which + " failed for case " + index, e);
        }
        if (!Double.isFinite(score)) {
            throw new RunFailedException(which + " for case " + index + " scored " + score, null);
        }
        return score;
    }
}
