package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class VerdictTest {

    @Test
    void wholeIntervalAboveZeroIsBetter() {
        assertEquals(Verdict.BETTER, Verdict.of(interval(0.01, 0.08)));
    }

    @Test
    void wholeIntervalBelowZeroIsWorse() {
        assertEquals(Verdict.WORSE, Verdict.of(interval(-0.08, -0.01)));
    }

    @Test
    void intervalCrossingZeroIsCantTell() {
        assertEquals(Verdict.CANT_TELL, Verdict.of(interval(-0.02, 0.05)));
    }

    // Touching zero isn't the same as being above it. Pass/fail checks produce exact zeros a lot.
    @Test
    void intervalThatTouchesZeroIsCantTell() {
        assertEquals(Verdict.CANT_TELL, Verdict.of(interval(0.0, 0.05)));
        assertEquals(Verdict.CANT_TELL, Verdict.of(interval(-0.05, 0.0)));
        assertEquals(Verdict.CANT_TELL, Verdict.of(interval(0.0, 0.0)));
    }

    @Test
    void intervalRejectsBoundsInTheWrongOrder() {
        assertThrows(IllegalArgumentException.class, () -> interval(0.05, 0.01));
    }

    @Test
    void intervalRejectsNaN() {
        assertThrows(IllegalArgumentException.class, () -> interval(Double.NaN, 0.01));
        assertThrows(IllegalArgumentException.class, () -> interval(0.01, Double.NaN));
    }

    @Test
    void intervalRejectsLevelsOutsideZeroToOne() {
        assertThrows(IllegalArgumentException.class, () -> new ConfidenceInterval(0, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new ConfidenceInterval(0, 1, 1));
    }

    private static ConfidenceInterval interval(double lower, double upper) {
        return new ConfidenceInterval(lower, upper, 0.95);
    }
}
