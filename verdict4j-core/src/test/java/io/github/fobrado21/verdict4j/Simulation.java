package io.github.fobrado21.verdict4j;

import java.util.Random;

/**
 * Seeded fake data for the calibration tests. Every case gets its own difficulty and every run
 * adds noise on top, which is roughly how real LLM output behaves.
 *
 * <p>Uses {@link Random} because the spec fixes its algorithm, so the data is the same on every JDK.
 */
final class Simulation {

    /** One simulated dataset: a baseline and a candidate score per case. */
    record Dataset(double[] baseline, double[] candidate) {}

    private Simulation() {}

    /**
     * Pass/fail checks. Each case passes at its own rate, drawn from [minRate, maxRate], and the
     * candidate passes at that rate plus {@code shift}. A case's score is the share of runs that passed.
     */
    static Dataset passFail(Random random, int cases, int runs, double minRate, double maxRate, double shift) {
        if (minRate + shift < 0 || maxRate + shift > 1) {
            throw new IllegalArgumentException("shifted pass rates must stay within [0, 1]");
        }
        double[] baseline = new double[cases];
        double[] candidate = new double[cases];
        for (int i = 0; i < cases; i++) {
            double rate = minRate + (maxRate - minRate) * random.nextDouble();
            baseline[i] = shareOfRunsPassed(random, runs, rate);
            candidate[i] = shareOfRunsPassed(random, runs, rate + shift);
        }
        return new Dataset(baseline, candidate);
    }

    /**
     * Scores on a 1-5 style scale. Each case has its own mean (some inputs are just harder), each
     * run adds noise, and the candidate adds {@code shift} to every case.
     */
    static Dataset scores(Random random, int cases, int runs, double shift) {
        double[] baseline = new double[cases];
        double[] candidate = new double[cases];
        for (int i = 0; i < cases; i++) {
            double caseMean = 3.5 + 0.6 * random.nextGaussian();
            baseline[i] = meanOfRuns(random, runs, caseMean);
            candidate[i] = meanOfRuns(random, runs, caseMean + shift);
        }
        return new Dataset(baseline, candidate);
    }

    private static double shareOfRunsPassed(Random random, int runs, double rate) {
        int passed = 0;
        for (int run = 0; run < runs; run++) {
            if (random.nextDouble() < rate) {
                passed++;
            }
        }
        return (double) passed / runs;
    }

    private static double meanOfRuns(Random random, int runs, double caseMean) {
        double sum = 0;
        for (int run = 0; run < runs; run++) {
            sum += caseMean + 0.5 * random.nextGaussian();
        }
        return sum / runs;
    }
}
