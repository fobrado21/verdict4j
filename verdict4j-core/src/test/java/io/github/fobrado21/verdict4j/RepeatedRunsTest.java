package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class RepeatedRunsTest {

    private static final List<String> CASES =
            IntStream.range(0, 20).mapToObj(Integer::toString).toList();

    @Test
    void runsEveryCaseTheGivenNumberOfTimesOnEachSide() {
        Map<String, Integer> baselineRuns = new HashMap<>();
        Map<String, Integer> candidateRuns = new HashMap<>();

        new RepeatedRuns(5).score(CASES,
                input -> baselineRuns.merge(input, 1, Integer::sum),
                input -> candidateRuns.merge(input, 1, Integer::sum));

        assertEquals(CASES.size(), baselineRuns.size());
        assertEquals(CASES.size(), candidateRuns.size());
        assertTrue(baselineRuns.values().stream().allMatch(runs -> runs == 5), baselineRuns.toString());
        assertTrue(candidateRuns.values().stream().allMatch(runs -> runs == 5), candidateRuns.toString());
    }

    // Each case scores its own index, so score i must land at position i.
    @Test
    void keepsEachScoreWithItsCase() {
        PairedScores scores = new RepeatedRuns(3).score(CASES, Double::parseDouble, Double::parseDouble);

        double[] expected = IntStream.range(0, CASES.size()).asDoubleStream().toArray();
        assertArrayEquals(expected, scores.baseline());
        assertArrayEquals(expected, scores.candidate());
    }

    @Test
    void averagesTheRunsOfEachCase() {
        Map<String, Integer> runsSoFar = new HashMap<>();
        Scorer<String> countsUp = input -> runsSoFar.merge(input, 1, Integer::sum) - 1;

        PairedScores scores = new RepeatedRuns(5).score(CASES, countsUp, input -> 1.0);

        // Each case scores 0, 1, 2, 3, 4 on the baseline, so its average is 2.
        for (int i = 0; i < CASES.size(); i++) {
            assertEquals(2.0, scores.baseline()[i]);
            assertEquals(1.0, scores.candidate()[i]);
        }
    }

    // A provider that slows down or changes mid-session should hit both sides alike.
    @Test
    void alternatesBetweenTheSides() {
        List<String> calls = new ArrayList<>();

        new RepeatedRuns(2).score(List.of("a", "b"),
                input -> { calls.add("baseline " + input); return 1; },
                input -> { calls.add("candidate " + input); return 1; });

        assertEquals(List.of(
                "baseline a", "candidate a", "baseline a", "candidate a",
                "baseline b", "candidate b", "baseline b", "candidate b"), calls);
    }

    // Scoring a failed call as 0 would make that side look worse than it is.
    @Test
    void aFailedRunStopsEverything() {
        List<String> calls = new ArrayList<>();
        Scorer<String> failsOnCaseThree = input -> {
            calls.add(input);
            if (input.equals("3")) {
                throw new IOException("connection reset");
            }
            return 1;
        };

        RunFailedException failure = assertThrows(RunFailedException.class,
                () -> new RepeatedRuns(5).score(CASES, input -> 1, failsOnCaseThree));

        assertEquals("candidate run 1 of 5 failed for case 3", failure.getMessage());
        assertInstanceOf(IOException.class, failure.getCause());
        assertEquals("3", calls.get(calls.size() - 1), "kept running after the failure");
    }

    @Test
    void aScoreThatIsNotANumberStopsEverything() {
        RunFailedException failure = assertThrows(RunFailedException.class,
                () -> new RepeatedRuns(2).score(CASES, input -> Double.NaN, input -> 1));

        assertEquals("baseline run 1 of 2 for case 0 scored NaN", failure.getMessage());
    }

    @Test
    void aClearGainIsCalledBetter() {
        Random random = new Random(10);
        double[] passRate = new double[40];
        for (int i = 0; i < passRate.length; i++) {
            passRate[i] = 0.4 + 0.3 * random.nextDouble();
        }
        Random baselineNoise = new Random(11);
        Random candidateNoise = new Random(12);
        List<Integer> cases = IntStream.range(0, passRate.length).boxed().toList();

        Comparison result = new RepeatedRuns(5).compare(cases,
                i -> baselineNoise.nextDouble() < passRate[i] ? 1 : 0,
                i -> candidateNoise.nextDouble() < passRate[i] + 0.3 ? 1 : 0);

        assertEquals(Verdict.BETTER, result.verdict(), result.toString());
        assertEquals(40, result.cases());
    }

    @Test
    void rejectsFewerThanOneRun() {
        assertThrows(IllegalArgumentException.class, () -> new RepeatedRuns(0));
    }

    @Test
    void rejectsMissingArguments() {
        RepeatedRuns runs = new RepeatedRuns(1);
        Scorer<String> scorer = input -> 1;

        assertThrows(NullPointerException.class, () -> runs.score(null, scorer, scorer));
        assertThrows(NullPointerException.class, () -> runs.score(CASES, null, scorer));
        assertThrows(NullPointerException.class, () -> runs.score(CASES, scorer, null));
    }

    @Test
    void anEmptyCaseListGivesNoScores() {
        PairedScores scores = new RepeatedRuns(3).score(List.of(), input -> 1, input -> 1);

        assertTrue(scores.baseline().length == 0 && scores.candidate().length == 0);
    }
}
