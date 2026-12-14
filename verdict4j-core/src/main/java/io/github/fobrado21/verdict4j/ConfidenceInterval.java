package io.github.fobrado21.verdict4j;

/**
 * A range that likely holds the true value, for example "between +0.02 and +0.08" at a 95% level.
 *
 * @param lower the low end
 * @param upper the high end
 * @param level how sure the range is meant to be, between 0 and 1 (0.95 means 95%)
 */
public record ConfidenceInterval(double lower, double upper, double level) {

    public ConfidenceInterval {
        if (Double.isNaN(lower) || Double.isNaN(upper)) {
            throw new IllegalArgumentException("bounds must be numbers, got [" + lower + ", " + upper + "]");
        }
        if (lower > upper) {
            throw new IllegalArgumentException("lower bound " + lower + " is above upper bound " + upper);
        }
        if (!(level > 0 && level < 1)) {
            throw new IllegalArgumentException("level must be between 0 and 1, got " + level);
        }
    }

    /** Whether {@code value} falls inside the range, ends included. */
    public boolean contains(double value) {
        return lower <= value && value <= upper;
    }
}
