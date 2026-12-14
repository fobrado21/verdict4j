package io.github.fobrado21.verdict4j;

import java.util.Arrays;
import java.util.Objects;

/**
 * Compares a baseline and a candidate that were scored on the same cases.
 *
 * <p>Each case is compared with itself (candidate minus baseline), which cancels out how hard
 * that case is. The cases are then resampled with replacement many times, and the spread of the
 * average difference gives a percentile confidence interval. If the whole interval is above zero
 * the candidate is better, below zero it's worse, otherwise we can't tell yet.
 *
 * <p>Scores are per case, usually the average over that case's runs, and higher must mean better.
 * Results are reproducible: the same scores and seed always give the same interval, on any JDK and
 * in any case order. Instances are immutable and safe to share.
 */
public final class PairedBootstrap {

    /**
     * {@link #compare} refuses fewer cases than this. With few cases a percentile interval runs a
     * bit narrow: in simulations with no real change, a 95% interval called a winner about 10% of
     * the time with 10 cases, 7-9% with 20, 6-7% with 40, and the expected 5% from about 200.
     */
    public static final int MIN_CASES = 10;

    private static final int MIN_RESAMPLES = 1_000;
    private static final int DEFAULT_RESAMPLES = 10_000;
    private static final double DEFAULT_LEVEL = 0.95;
    private static final long DEFAULT_SEED = 42;

    private final int resamples;
    private final double level;
    private final long seed;

    /** 10,000 resamples, a 95% interval and a fixed seed. */
    public PairedBootstrap() {
        this(DEFAULT_RESAMPLES, DEFAULT_LEVEL, DEFAULT_SEED);
    }

    private PairedBootstrap(int resamples, double level, long seed) {
        if (resamples < MIN_RESAMPLES) {
            throw new IllegalArgumentException("resamples must be at least " + MIN_RESAMPLES + ", got " + resamples);
        }
        if (!(level > 0 && level < 1)) {
            throw new IllegalArgumentException("level must be between 0 and 1, got " + level);
        }
        this.resamples = resamples;
        this.level = level;
        this.seed = seed;
    }

    /** More resamples make the interval's ends less noisy, and the comparison slower. */
    public PairedBootstrap withResamples(int resamples) {
        return new PairedBootstrap(resamples, level, seed);
    }

    /** The confidence level, between 0 and 1. The default is 0.95. */
    public PairedBootstrap withLevel(double level) {
        return new PairedBootstrap(resamples, level, seed);
    }

    public PairedBootstrap withSeed(long seed) {
        return new PairedBootstrap(resamples, level, seed);
    }

    /**
     * Compares the two sides. {@code baseline[i]} and {@code candidate[i]} must be scores for the
     * same case.
     *
     * @throws IllegalArgumentException if the sides have different lengths, there are fewer than
     *     {@link #MIN_CASES} cases, or a score is NaN or infinite
     */
    public Comparison compare(double[] baseline, double[] candidate) {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(candidate, "candidate");
        if (baseline.length != candidate.length) {
            throw new IllegalArgumentException("baseline has " + baseline.length + " cases but candidate has "
                    + candidate.length + "; every case needs a score on both sides");
        }
        int cases = baseline.length;
        if (cases < MIN_CASES) {
            throw new IllegalArgumentException("need at least " + MIN_CASES + " cases to compare, got " + cases);
        }
        requireFinite(baseline, "baseline");
        requireFinite(candidate, "candidate");

        double[] differences = new double[cases];
        for (int i = 0; i < cases; i++) {
            differences[i] = candidate[i] - baseline[i];
        }
        // Resampling picks positions, so sort first to make the result independent of case order.
        Arrays.sort(differences);

        SplitMix64 random = new SplitMix64(seed);
        double[] means = new double[resamples];
        for (int r = 0; r < resamples; r++) {
            double sum = 0;
            for (int i = 0; i < cases; i++) {
                sum += differences[random.nextInt(cases)];
            }
            means[r] = sum / cases;
        }
        Arrays.sort(means);

        double tail = (1 - level) / 2;
        var interval = new ConfidenceInterval(percentile(means, tail), percentile(means, 1 - tail), level);
        return new Comparison(cases, mean(baseline), mean(candidate), mean(differences), interval,
                Verdict.of(interval));
    }

    /** Linear interpolation between the closest ranks (R's type 7, NumPy's default). */
    static double percentile(double[] sorted, double q) {
        double rank = (sorted.length - 1) * q;
        int below = (int) Math.floor(rank);
        int above = Math.min(below + 1, sorted.length - 1);
        return sorted[below] + (rank - below) * (sorted[above] - sorted[below]);
    }

    private static double mean(double[] values) {
        double sum = 0;
        for (double value : values) {
            sum += value;
        }
        return sum / values.length;
    }

    private static void requireFinite(double[] scores, String side) {
        for (int i = 0; i < scores.length; i++) {
            if (!Double.isFinite(scores[i])) {
                throw new IllegalArgumentException(side + " score for case " + i + " is " + scores[i]);
            }
        }
    }
}
