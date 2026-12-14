package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Checks the bootstrap over thousands of simulated datasets, not single examples.
 *
 * <p>With no real change, a 95% interval should still call a winner about 5% of the time, split
 * evenly between "better" and "worse". Expecting "can't tell" from one such dataset would make a
 * flaky test. With a big change, it should get the direction right nearly every time.
 *
 * <p>Resamples drop to 2,000 here to keep the suite fast. That adds a little noise to each interval
 * but doesn't change how often the method is right.
 */
class PairedBootstrapCalibrationTest {

    private static final int SIMULATIONS = 2_000;
    private static final PairedBootstrap BOOTSTRAP = new PairedBootstrap().withResamples(2_000);

    // With 2,000 simulations the standard error of a 5% rate is about half a point, so each band
    // is about three standard errors either side of the target.
    private static final double MIN_CONFIDENT_RATE = 0.035;
    private static final double MAX_CONFIDENT_RATE = 0.065;
    private static final double MIN_ONE_SIDED_RATE = 0.015;
    private static final double MAX_ONE_SIDED_RATE = 0.036;

    @ParameterizedTest(name = "pass rates {0} to {1}")
    @CsvSource({"0.30, 0.95", "0.90, 1.00"})
    void withNoChangePassFailChecksCallAWinnerAboutFivePercentOfTheTime(double minRate, double maxRate) {
        Tally tally = simulate(1, random -> Simulation.passFail(random, 200, 5, minRate, maxRate, 0.0), 0.0);
        assertFalseAlarmRates(tally);
    }

    @Test
    void withNoChangeScoresCallAWinnerAboutFivePercentOfTheTime() {
        Tally tally = simulate(2, random -> Simulation.scores(random, 200, 5, 0.0), 0.0);
        assertFalseAlarmRates(tally);
    }

    @Test
    void withARealChangeTheIntervalCoversTheTruthAboutNinetyFivePercentOfTheTime() {
        Tally tally = simulate(3, random -> Simulation.scores(random, 200, 5, 0.15), 0.15);
        double coverage = tally.rate(tally.covered());
        assertTrue(coverage >= 0.935 && coverage <= 0.965, "coverage was " + coverage);
    }

    @Test
    void aBigImprovementIsCalledBetterNearlyAlways() {
        Tally tally = simulate(4, random -> Simulation.passFail(random, 40, 5, 0.50, 0.75, 0.20), 0.20);
        assertTrue(tally.rate(tally.better()) >= 0.97, "called better " + tally.rate(tally.better()));
        assertEquals(0, tally.worse(), "called worse");
    }

    @Test
    void aBigRegressionIsCalledWorseNearlyAlways() {
        Tally tally = simulate(5, random -> Simulation.passFail(random, 40, 5, 0.50, 0.75, -0.20), -0.20);
        assertTrue(tally.rate(tally.worse()) >= 0.97, "called worse " + tally.rate(tally.worse()));
        assertEquals(0, tally.better(), "called better");
    }

    @Test
    void aBigImprovementInScoresIsCalledBetterNearlyAlways() {
        Tally tally = simulate(6, random -> Simulation.scores(random, 40, 5, 0.30), 0.30);
        assertTrue(tally.rate(tally.better()) >= 0.99, "called better " + tally.rate(tally.better()));
        assertEquals(0, tally.worse(), "called worse");
    }

    @Test
    void withNoChangeTheWholePipelineCallsAWinnerAboutFivePercentOfTheTime() {
        Tally tally = simulate(7, random -> throughTheFakeModel(random, 200, 0.30, 0.95, 0.0), 0.0);
        assertFalseAlarmRates(tally);
    }

    @Test
    void aBigImprovementThroughTheWholePipelineIsCalledBetterNearlyAlways() {
        Tally tally = simulate(8, random -> throughTheFakeModel(random, 40, 0.50, 0.75, 0.20), 0.20);
        assertTrue(tally.rate(tally.better()) >= 0.97, "called better " + tally.rate(tally.better()));
        assertEquals(0, tally.worse(), "called worse");
    }

    // Case difficulty comes from the input, so both sides share it. Run noise comes from each
    // model's own seed, so it's independent between the sides.
    private static Simulation.Dataset throughTheFakeModel(
            Random random, int cases, double minRate, double maxRate, double shift) {
        long batch = random.nextLong();
        List<String> inputs = IntStream.range(0, cases).mapToObj(i -> batch + "/" + i).toList();
        var difficulty = FakeModel.passRateByInput(minRate, maxRate);
        FakeModel baseline = new FakeModel(random.nextLong(), difficulty);
        FakeModel candidate = new FakeModel(random.nextLong(), request -> difficulty.applyAsDouble(request) + shift);
        PairedScores scores = new RepeatedRuns(5)
                .score(inputs, RepeatedRunsTest.scorer(baseline), RepeatedRunsTest.scorer(candidate));
        return new Simulation.Dataset(scores.baseline(), scores.candidate());
    }

    private static void assertFalseAlarmRates(Tally tally) {
        double confident = tally.rate(tally.better() + tally.worse());
        double better = tally.rate(tally.better());
        double worse = tally.rate(tally.worse());
        String summary = "better " + better + ", worse " + worse;
        assertTrue(confident >= MIN_CONFIDENT_RATE && confident <= MAX_CONFIDENT_RATE, summary);
        // A lopsided split would point at an off-by-one in the percentiles.
        assertTrue(better >= MIN_ONE_SIDED_RATE && better <= MAX_ONE_SIDED_RATE, summary);
        assertTrue(worse >= MIN_ONE_SIDED_RATE && worse <= MAX_ONE_SIDED_RATE, summary);
    }

    static Tally simulate(long seed, Function<Random, Simulation.Dataset> scenario, double trueDifference) {
        // Each simulation gets its own bootstrap seed. With one shared seed, every dataset of the
        // same size would be resampled with the same indices, and that plan's quirks wouldn't
        // average out. Everything is drawn in order from one Random first, so running the
        // comparisons in parallel can't change the counts.
        Random random = new Random(seed);
        Simulation.Dataset[] datasets = new Simulation.Dataset[SIMULATIONS];
        long[] bootstrapSeeds = new long[SIMULATIONS];
        for (int i = 0; i < SIMULATIONS; i++) {
            datasets[i] = scenario.apply(random);
            bootstrapSeeds[i] = random.nextLong();
        }
        Comparison[] results = new Comparison[SIMULATIONS];
        Arrays.parallelSetAll(results, i -> BOOTSTRAP.withSeed(bootstrapSeeds[i])
                .compare(datasets[i].baseline(), datasets[i].candidate()));

        int better = 0;
        int worse = 0;
        int covered = 0;
        for (Comparison result : results) {
            switch (result.verdict()) {
                case BETTER -> better++;
                case WORSE -> worse++;
                case CANT_TELL -> { }
            }
            if (result.interval().contains(trueDifference)) {
                covered++;
            }
        }
        return new Tally(better, worse, covered);
    }

    record Tally(int better, int worse, int covered) {
        double rate(int count) {
            return (double) count / SIMULATIONS;
        }
    }
}
