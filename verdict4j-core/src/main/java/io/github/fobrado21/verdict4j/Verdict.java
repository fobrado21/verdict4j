package io.github.fobrado21.verdict4j;

/** Whether a change made things better, worse, or it's too early to say. Higher scores are better. */
public enum Verdict {

    /** The whole interval for the change is above zero. */
    BETTER,

    /** The whole interval for the change is below zero. */
    WORSE,

    /** The interval includes zero, so the difference could still be noise. */
    CANT_TELL;

    /**
     * Reads the verdict off an interval for the change (candidate minus baseline). An interval that
     * only touches zero is not enough to call it.
     */
    public static Verdict of(ConfidenceInterval change) {
        if (change.lower() > 0) {
            return BETTER;
        }
        if (change.upper() < 0) {
            return WORSE;
        }
        return CANT_TELL;
    }
}
