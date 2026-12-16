package io.github.fobrado21.verdict4j.fake;

import static io.github.fobrado21.verdict4j.Checks.check;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.fobrado21.verdict4j.Case;
import io.github.fobrado21.verdict4j.Comparison;
import io.github.fobrado21.verdict4j.Experiment;
import io.github.fobrado21.verdict4j.Model;
import io.github.fobrado21.verdict4j.ModelRequest;
import io.github.fobrado21.verdict4j.PairedBootstrap;
import io.github.fobrado21.verdict4j.PromptUnderTest;
import io.github.fobrado21.verdict4j.ResponseCache;
import io.github.fobrado21.verdict4j.Verdict;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * Puts the fake through the same calibration as the bootstrap, using only public API. If the two
 * sides shared noise, a no-change comparison would almost never call a winner; if the fake's noise
 * were off in some other way, the rate would drift from 5%.
 *
 * <p>Same bands as the core calibration tests: about three standard errors either side of the
 * target at 2,000 simulations.
 */
class FakeModelCalibrationTest {

    private static final int SIMULATIONS = 2_000;
    private static final int RUNS = 5;
    private static final PairedBootstrap BOOTSTRAP = new PairedBootstrap().withResamples(2_000);

    @Test
    void twoFakesWithTheSamePassRatesCallAWinnerAboutFivePercentOfTheTime() {
        Tally tally = simulate(1, random -> {
            var difficulty = FakeModel.passRateByInput(0.30, 0.95);
            return new Setup(inputs(random, 200),
                    FakeModel.of(random.nextLong(), difficulty), "",
                    FakeModel.of(random.nextLong(), difficulty), "");
        });
        assertFalseAlarmRates(tally);
    }

    @Test
    void oneFakeWithTwoPromptsCallsAWinnerAboutFivePercentOfTheTime() {
        Tally tally = simulate(2, random -> {
            FakeModel model = FakeModel.of(random.nextLong(), FakeModel.passRateByInput(0.30, 0.95));
            return new Setup(inputs(random, 200), model, "Old prompt.", model, "New prompt.");
        });
        assertFalseAlarmRates(tally);
    }

    // The same version on both sides, through Experiment and a response cache. If the cache ever let
    // the candidate reuse the baseline's answers, every case would tie and no winner would ever be
    // called: the rate would fall to 0 instead of staying near 5%.
    @Test
    void theSameVersionOnBothSidesThroughTheCacheCallsAWinnerAboutFivePercentOfTheTime() {
        Random random = new Random(4);
        int simulations = SIMULATIONS;
        List<List<Case>> caseSets = new ArrayList<>();
        long[] modelSeeds = new long[simulations];
        long[] bootstrapSeeds = new long[simulations];
        for (int i = 0; i < simulations; i++) {
            caseSets.add(inputs(random, 200).stream().map(input -> Case.of(input, input, Map.of())).toList());
            modelSeeds[i] = random.nextLong();
            bootstrapSeeds[i] = random.nextLong();
        }
        Comparison[] results = new Comparison[simulations];
        Arrays.parallelSetAll(results, i -> {
            PromptUnderTest same = PromptUnderTest.of("", FakeModel.of(modelSeeds[i], FakeModel.passRateByInput(0.30, 0.95)));
            return Experiment.of(caseSets.get(i)).withRuns(RUNS).withBootstrap(BOOTSTRAP.withSeed(bootstrapSeeds[i]))
                    .withCache(ResponseCache.inMemory())
                    .compare(same, same, (c, version) -> check(version.run(c.input())).contains(FakeModel.RIGHT))
                    .comparison();
        });
        int better = 0;
        int worse = 0;
        for (Comparison result : results) {
            better += result.verdict() == Verdict.BETTER ? 1 : 0;
            worse += result.verdict() == Verdict.WORSE ? 1 : 0;
        }
        assertFalseAlarmRates(new Tally(better, worse));
    }

    @Test
    void aBigImprovementIsCalledBetterNearlyAlways() {
        Tally tally = simulate(3, random -> {
            var difficulty = FakeModel.passRateByInput(0.50, 0.75);
            return new Setup(inputs(random, 40),
                    FakeModel.of(random.nextLong(), difficulty), "",
                    FakeModel.of(random.nextLong(), request -> difficulty.applyAsDouble(request) + 0.20), "");
        });
        assertTrue(tally.rate(tally.better()) >= 0.97, "called better " + tally.rate(tally.better()));
        assertEquals(0, tally.worse(), "called worse");
    }

    private static void assertFalseAlarmRates(Tally tally) {
        double confident = tally.rate(tally.better() + tally.worse());
        double better = tally.rate(tally.better());
        double worse = tally.rate(tally.worse());
        String summary = "better " + better + ", worse " + worse;
        assertTrue(confident >= 0.035 && confident <= 0.065, summary);
        assertTrue(better >= 0.015 && better <= 0.036, summary);
        assertTrue(worse >= 0.015 && worse <= 0.036, summary);
    }

    private record Setup(List<String> inputs, Model baseline, String baselinePrompt, Model candidate,
            String candidatePrompt) {}

    private record Tally(int better, int worse) {
        double rate(int count) {
            return (double) count / SIMULATIONS;
        }
    }

    // New inputs per simulation, so case difficulty varies between simulations too.
    private static List<String> inputs(Random random, int cases) {
        long batch = random.nextLong();
        return IntStream.range(0, cases).mapToObj(i -> batch + "/" + i).toList();
    }

    private static Tally simulate(long seed, Function<Random, Setup> scenario) {
        Random random = new Random(seed);
        Setup[] setups = new Setup[SIMULATIONS];
        long[] bootstrapSeeds = new long[SIMULATIONS];
        for (int i = 0; i < SIMULATIONS; i++) {
            setups[i] = scenario.apply(random);
            bootstrapSeeds[i] = random.nextLong();
        }
        // The fake's answers don't depend on call order, so running in parallel can't change them.
        Comparison[] results = new Comparison[SIMULATIONS];
        Arrays.parallelSetAll(results, i -> compare(setups[i], bootstrapSeeds[i]));

        int better = 0;
        int worse = 0;
        for (Comparison result : results) {
            better += result.verdict() == Verdict.BETTER ? 1 : 0;
            worse += result.verdict() == Verdict.WORSE ? 1 : 0;
        }
        return new Tally(better, worse);
    }

    private static Comparison compare(Setup setup, long bootstrapSeed) {
        int cases = setup.inputs().size();
        double[] baseline = new double[cases];
        double[] candidate = new double[cases];
        for (int i = 0; i < cases; i++) {
            String input = setup.inputs().get(i);
            for (int run = 0; run < RUNS; run++) {
                baseline[i] += passed(setup.baseline(), setup.baselinePrompt(), input) / RUNS;
                candidate[i] += passed(setup.candidate(), setup.candidatePrompt(), input) / RUNS;
            }
        }
        return BOOTSTRAP.withSeed(bootstrapSeed).compare(baseline, candidate);
    }

    private static double passed(Model model, String systemPrompt, String input) {
        return FakeModel.RIGHT.equals(model.generate(ModelRequest.of(systemPrompt, input)).text()) ? 1 : 0;
    }
}
