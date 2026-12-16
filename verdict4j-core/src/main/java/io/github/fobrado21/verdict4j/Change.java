package io.github.fobrado21.verdict4j;

import java.util.Objects;

/**
 * How something measured per answer moved from the baseline to the candidate: latency, tokens or
 * cost. Both sides are averages over every run, and the interval is for the difference, from the
 * same paired bootstrap as the verdict. There's no verdict here: whether more is better depends on
 * what's measured.
 */
public final class Change {

    private final double baseline;
    private final double candidate;
    private final ConfidenceInterval interval;

    Change(double baseline, double candidate, ConfidenceInterval interval) {
        this.baseline = baseline;
        this.candidate = candidate;
        this.interval = Objects.requireNonNull(interval, "interval");
    }

    /** The baseline's average per answer. */
    public double baseline() {
        return baseline;
    }

    /** The candidate's average per answer. */
    public double candidate() {
        return candidate;
    }

    /** {@code candidate() - baseline()}. */
    public double difference() {
        return candidate - baseline;
    }

    /** Where the true difference probably lies. */
    public ConfidenceInterval interval() {
        return interval;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Change that
                && Double.compare(baseline, that.baseline) == 0
                && Double.compare(candidate, that.candidate) == 0
                && interval.equals(that.interval);
    }

    @Override
    public int hashCode() {
        return Objects.hash(baseline, candidate, interval);
    }

    @Override
    public String toString() {
        return "Change[baseline=" + baseline + ", candidate=" + candidate + ", interval=" + interval + "]";
    }
}
