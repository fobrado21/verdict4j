package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

class PairedBootstrapTest {

    private static final int CASES = Math.max(PairedBootstrap.MIN_CASES, 20);

    private final PairedBootstrap bootstrap = new PairedBootstrap();

    @Test
    void reportsBothMeansAndTheDifference() {
        double[] baseline = new double[CASES];
        double[] candidate = new double[CASES];
        for (int i = 0; i < CASES; i++) {
            baseline[i] = i % 2 == 0 ? 0.6 : 0.8;
            candidate[i] = 0.9;
        }

        Comparison result = bootstrap.compare(baseline, candidate);

        assertEquals(CASES, result.cases());
        assertEquals(0.7, result.baselineMean(), 1e-12);
        assertEquals(0.9, result.candidateMean(), 1e-12);
        assertEquals(0.2, result.difference(), 1e-12);
    }

    @Test
    void identicalScoresGiveAZeroWidthIntervalAndCantTell() {
        double[] scores = noisy(1).baseline();

        Comparison result = bootstrap.compare(scores, scores.clone());

        assertEquals(0.0, result.difference());
        assertEquals(0.0, result.interval().lower());
        assertEquals(0.0, result.interval().upper());
        assertEquals(Verdict.CANT_TELL, result.verdict());
    }

    @Test
    void theSameGainOnEveryCaseIsBetter() {
        double[] baseline = filled(0.5);
        double[] candidate = filled(0.75);

        Comparison result = bootstrap.compare(baseline, candidate);

        assertEquals(new ConfidenceInterval(0.25, 0.25, 0.95), result.interval());
        assertEquals(Verdict.BETTER, result.verdict());
    }

    @Test
    void theSameSeedGivesTheSameResult() {
        Simulation.Dataset data = noisy(2);

        assertEquals(
                bootstrap.compare(data.baseline(), data.candidate()),
                bootstrap.compare(data.baseline(), data.candidate()));
    }

    // Pinned so CI on every JDK proves a seed reproduces the exact same interval. If this changes,
    // old results stop reproducing; that needs a deliberate decision, not a quick update.
    @Test
    void aFixedInputAndSeedGiveTheSameIntervalEverywhere() {
        double[] baseline = {3.214, 4.087, 2.861, 3.902, 4.415, 3.033, 3.618, 2.547, 4.006, 3.329, 3.781, 2.954};
        double[] candidate = {3.598, 4.021, 3.137, 4.276, 4.533, 3.412, 3.566, 3.019, 4.198, 3.247, 4.104, 3.312};

        Comparison result = new PairedBootstrap().compare(baseline, candidate);

        assertEquals(0.11124791666666659, result.interval().lower());
        assertEquals(0.32583541666666654, result.interval().upper());
        assertEquals(Verdict.BETTER, result.verdict());
    }

    @Test
    void theSeedDrivesTheResampling() {
        Simulation.Dataset data = noisy(3);

        Comparison first = bootstrap.withSeed(1).compare(data.baseline(), data.candidate());
        Comparison second = bootstrap.withSeed(2).compare(data.baseline(), data.candidate());

        assertNotEquals(first.interval().lower(), second.interval().lower());
    }

    // Reordering the cases file shouldn't move the numbers.
    @Test
    void theOrderOfCasesDoesNotChangeTheInterval() {
        Simulation.Dataset data = noisy(4);
        double[] baseline = reversed(data.baseline());
        double[] candidate = reversed(data.candidate());

        assertEquals(
                bootstrap.compare(data.baseline(), data.candidate()).interval(),
                bootstrap.compare(baseline, candidate).interval());
    }

    @Test
    void theIntervalContainsTheObservedDifference() {
        Simulation.Dataset data = noisy(5);

        Comparison result = bootstrap.compare(data.baseline(), data.candidate());

        assertTrue(result.interval().contains(result.difference()), result.toString());
    }

    @Test
    void aLowerLevelGivesANarrowerInterval() {
        Simulation.Dataset data = noisy(6);

        ConfidenceInterval wide = bootstrap.compare(data.baseline(), data.candidate()).interval();
        ConfidenceInterval narrow = bootstrap.withLevel(0.80).compare(data.baseline(), data.candidate()).interval();

        assertEquals(0.80, narrow.level());
        assertTrue(narrow.lower() > wide.lower() && narrow.upper() < wide.upper(), wide + " vs " + narrow);
    }

    @Test
    void rejectsSidesWithDifferentCaseCounts() {
        double[] baseline = filled(0.5);
        double[] candidate = Arrays.copyOf(baseline, CASES - 1);

        assertThrows(IllegalArgumentException.class, () -> bootstrap.compare(baseline, candidate));
    }

    // With one case every resample is the same, so the interval would have zero width and look
    // certain. Too few cases has to be refused, not reported as confident.
    @Test
    void rejectsTooFewCases() {
        double[] baseline = new double[PairedBootstrap.MIN_CASES - 1];
        double[] candidate = new double[PairedBootstrap.MIN_CASES - 1];
        Arrays.fill(candidate, 1.0);

        assertThrows(IllegalArgumentException.class, () -> bootstrap.compare(baseline, candidate));
        assertThrows(IllegalArgumentException.class, () -> bootstrap.compare(new double[] {0}, new double[] {1}));
    }

    @Test
    void rejectsScoresThatAreNotNumbers() {
        double[] good = filled(0.5);
        for (double bad : new double[] {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            double[] withBad = filled(0.5);
            withBad[3] = bad;
            assertThrows(IllegalArgumentException.class, () -> bootstrap.compare(withBad, good));
            assertThrows(IllegalArgumentException.class, () -> bootstrap.compare(good, withBad));
        }
    }

    @Test
    void rejectsMissingScores() {
        double[] scores = filled(0.5);

        assertThrows(NullPointerException.class, () -> bootstrap.compare(null, scores));
        assertThrows(NullPointerException.class, () -> bootstrap.compare(scores, null));
    }

    @Test
    void rejectsBadSettings() {
        assertThrows(IllegalArgumentException.class, () -> bootstrap.withLevel(0));
        assertThrows(IllegalArgumentException.class, () -> bootstrap.withLevel(1));
        assertThrows(IllegalArgumentException.class, () -> bootstrap.withLevel(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> bootstrap.withResamples(999));
    }

    @Test
    void percentileInterpolatesBetweenNeighbours() {
        double[] sorted = {1, 2, 3, 4, 5};

        assertEquals(1.0, PairedBootstrap.percentile(sorted, 0.0));
        assertEquals(2.0, PairedBootstrap.percentile(sorted, 0.25));
        assertEquals(3.0, PairedBootstrap.percentile(sorted, 0.5));
        assertEquals(5.0, PairedBootstrap.percentile(sorted, 1.0));
        assertEquals(15.0, PairedBootstrap.percentile(new double[] {10, 20}, 0.5));
        assertEquals(12.5, PairedBootstrap.percentile(new double[] {10, 20}, 0.25));
    }

    private static Simulation.Dataset noisy(long seed) {
        return Simulation.scores(new Random(seed), CASES, 5, 0.1);
    }

    private static double[] filled(double value) {
        double[] scores = new double[CASES];
        Arrays.fill(scores, value);
        return scores;
    }

    private static double[] reversed(double[] scores) {
        double[] copy = new double[scores.length];
        for (int i = 0; i < scores.length; i++) {
            copy[i] = scores[scores.length - 1 - i];
        }
        return copy;
    }
}
