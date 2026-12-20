package io.github.fobrado21.verdict4j;

import static io.github.fobrado21.verdict4j.Checks.check;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ExperimentTest {

    private static final List<Case> CASES = cases(20);

    @Test
    void runsEveryCaseSeveralTimesOnBothVersions() {
        Map<String, Integer> runs = new HashMap<>();

        Experiment.of(CASES).withRuns(3).compare("old", "new", (c, version) -> runs.merge(version + " " + c.id(), 1, Integer::sum));

        assertEquals(40, runs.size());
        assertTrue(runs.values().stream().allMatch(count -> count == 3), runs.toString());
    }

    @Test
    void handsEachRunItsCaseAndVersion() {
        List<String> calls = new ArrayList<>();

        Experiment.of(CASES).withRuns(1).compare("old", "new", (c, version) -> calls.add(c.id() + "/" + version));

        assertEquals(List.of("c-0/old", "c-0/new", "c-1/old", "c-1/new"), calls.subList(0, 4));
    }

    @Test
    void countsPassedRunsAndKeepsTheReasonsPerCase() {
        ExperimentResult result = Experiment.of(CASES).withRuns(3).compare("old", "new", (c, version) -> {
            if (version.equals("old") && c.id().equals("c-1")) {
                check("no number here").contains("1234");
            }
        });

        CaseResult second = result.cases().get(1);
        assertEquals("c-1", second.testCase().id());
        assertEquals(0, second.baselinePassed());
        assertEquals(3, second.candidatePassed());
        assertEquals(3, second.baselineFailures().size());
        assertEquals("expected the answer to contain \"1234\". Answer: \"no number here\"",
                second.baselineFailures().get(0));
        assertEquals(List.of(), second.candidateFailures());
        assertEquals(3, result.cases().get(0).baselinePassed());
    }

    @Test
    void aClearGainIsBetter() {
        ExperimentResult result = Experiment.of(CASES).compare("old", "new", (c, version) -> {
            if (version.equals("old") && index(c) % 2 == 1) {
                throw new AssertionError("odd cases fail on the old version");
            }
        });

        assertEquals(0.5, result.comparison().baselineMean());
        assertEquals(1.0, result.comparison().candidateMean());
        assertEquals(Verdict.BETTER, result.comparison().verdict());
        assertEquals(Experiment.DEFAULT_RUNS, result.runs());
    }

    @Test
    void identicalVersionsCantBeTold() {
        ExperimentResult result = Experiment.of(CASES).compare("old", "new", (c, version) -> { });

        assertEquals(Verdict.CANT_TELL, result.comparison().verdict());
        assertEquals(0.0, result.comparison().difference());
    }

    // Model calls cost money, so a comparison that can't give a verdict must fail before the first one.
    @Test
    void refusesTooFewCasesBeforeRunningAnything() {
        List<String> calls = new ArrayList<>();

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> Experiment.of(cases(9)).compare("old", "new", (c, version) -> calls.add(c.id())));

        assertEquals("need at least 10 cases to compare, got 9", failure.getMessage());
        assertEquals(List.of(), calls);
    }

    // Results are matched up by id, so two cases can't share one.
    @Test
    void refusesTheSameIdTwice() {
        List<Case> twice = new ArrayList<>(CASES);
        twice.add(Case.of("c-3", "again", Map.of()));

        assertEquals("two cases have the id \"c-3\"",
                assertThrows(IllegalArgumentException.class, () -> Experiment.of(twice)).getMessage());
    }

    @Test
    void aBrokenRunStopsEverythingAndNamesTheCase() {
        RunFailedException failure = assertThrows(RunFailedException.class,
                () -> Experiment.of(CASES).compare("old", "new", (c, version) -> {
                    if (version.equals("new") && c.id().equals("c-3")) {
                        throw new IOException("timeout");
                    }
                }));

        assertEquals("candidate run 1 of 5 failed for case \"c-3\"", failure.getMessage());
    }

    @Test
    void noticesWhenEveryRunFailedOnBothSides() {
        ExperimentResult broken = Experiment.of(CASES).compare("old", "new", (c, version) -> {
            throw new AssertionError("misspelt expected value");
        });
        ExperimentResult fine = Experiment.of(CASES).compare("old", "new", (c, version) -> {
            if (index(c) > 0) {
                throw new AssertionError("most fail");
            }
        });

        assertTrue(broken.everyRunFailed());
        assertFalse(fine.everyRunFailed());
    }

    @Test
    void summarizesTheResult() {
        ExperimentResult result = Experiment.of(CASES).withRuns(3).compare("old", "new", (c, version) -> { });

        assertEquals("""
                20 cases, 3 runs each
                baseline   100.0% of runs passed
                candidate  100.0% of runs passed
                change     +0.0 points, 95% interval +0.0 to +0.0
                verdict    can't tell yet
                note       every case gave the same result on all 3 runs, on both sides: 1 run per case would \
                have given this result with 3 times fewer calls""", result.summary());
    }

    // A model that answers the same every time makes the extra runs pure cost. Then the per-case
    // scores, and so the verdict, are exactly what 1 run would have given.
    @Test
    void notesWhenNoCaseVariedBetweenRuns() {
        ExperimentResult result = Experiment.of(CASES).compare("old", "new", (c, version) -> {
            if (version.equals("old") && index(c) >= 5) {
                throw new AssertionError("always fails on the old version");
            }
        });

        assertTrue(result.summary().endsWith("\nnote       every case gave the same result on all 5 runs, on both "
                + "sides: 1 run per case would have given this result with 5 times fewer calls"), result.summary());
    }

    @Test
    void saysNothingWhenRunsVaried() {
        Map<String, Integer> runsSoFar = new HashMap<>();
        ExperimentResult result = Experiment.of(CASES).withRuns(2).compare("old", "new", (c, version) -> {
            int run = runsSoFar.merge(version + c.id(), 1, Integer::sum);
            if (c.id().equals("c-4") && run == 1) {
                throw new AssertionError("fails only the first time");
            }
        });

        assertFalse(result.summary().contains("\nnote"), result.summary());
    }

    @Test
    void saysNothingWithASingleRun() {
        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare("old", "new", (c, version) -> { });

        assertFalse(result.summary().contains("\nnote"), result.summary());
        assertTrue(result.summary().startsWith("20 cases, 1 run each\n"), result.summary());
    }

    @Test
    void theSummaryShowsTheCasesThatGotWorseMostFirst() {
        ExperimentResult result = Experiment.of(CASES).withRuns(2).compare("old", "new", (c, version) -> {
            int i = index(c);
            boolean failsEveryRun = i == 3 || i == 5 || i == 7 || i == 9;
            if (version.equals("new") && failsEveryRun) {
                check("Sorry, no idea.").contains("order " + i);
            }
        });

        String summary = result.summary();
        assertEquals(Verdict.WORSE, result.comparison().verdict());
        assertTrue(summary.contains("""
                verdict    worse
                got worse  c-3: 2/2 -> 0/2 runs passed (expected the answer to contain "order 3". Answer: "Sorry, no idea.")
                           c-5: 2/2 -> 0/2 runs passed (expected the answer to contain "order 5". Answer: "Sorry, no idea.")
                           c-7: 2/2 -> 0/2 runs passed (expected the answer to contain "order 7". Answer: "Sorry, no idea.")
                           and 1 more"""), summary);
    }

    // At a high pass rate a case or two always loses a run. Under "better" that's noise, and listing
    // it would read like a contradiction.
    @Test
    void theSummaryListsCasesThatGotWorseOnlyWhenTheVerdictIsWorse() {
        ExperimentResult result = Experiment.of(CASES).withRuns(2).compare("old", "new", (c, version) -> {
            int i = index(c);
            if (version.equals("old") && i >= 5) {
                throw new AssertionError("the old version fails most cases");
            }
            if (version.equals("new") && i == 0) {
                throw new AssertionError("the new version fails this one");
            }
        });

        assertEquals(Verdict.BETTER, result.comparison().verdict());
        assertTrue(result.summary().contains("\nverdict    better"), result.summary());
        assertFalse(result.summary().contains("got worse"), result.summary());
    }

    // A broken test gets the warning, not a note about runs that never varied.
    @Test
    void theSummaryWarnsWhenEveryRunFailed() {
        ExperimentResult result = Experiment.of(CASES).withRuns(3).compare("old", "new", (c, version) -> {
            throw new AssertionError("misspelt expected value");
        });

        assertTrue(result.summary().endsWith("\nwarning    every run failed on both sides, so the test itself is "
                + "probably broken. First failure (c-0): misspelt expected value"), result.summary());
        assertFalse(result.summary().contains("\nnote"), result.summary());
    }

    @Test
    void runningCallsInParallelGivesTheSameResult() {
        CaseRun<String> run = (c, version) -> {
            if (version.equals("old") && index(c) % 3 == 0) {
                throw new AssertionError("fails on the old version");
            }
        };

        ExperimentResult sequential = Experiment.of(CASES).compare("old", "new", run);
        ExperimentResult parallel = Experiment.of(CASES).withConcurrency(6).compare("old", "new", run);

        assertEquals(sequential.comparison(), parallel.comparison());
        assertEquals(sequential.summary(), parallel.summary());
    }

    @Test
    void rejectsBadSettings() {
        assertThrows(IllegalArgumentException.class, () -> Experiment.of(CASES).withRuns(0));
        assertThrows(IllegalArgumentException.class, () -> Experiment.of(CASES).withConcurrency(0));
        assertThrows(NullPointerException.class, () -> Experiment.of(null));
        assertThrows(NullPointerException.class, () -> Experiment.of(CASES).withBootstrap(null));
        assertThrows(NullPointerException.class, () -> Experiment.of(CASES).compare("a", "b", null));
        assertThrows(NullPointerException.class, () -> Experiment.of(CASES).compare(null, "b", (c, v) -> { }));
        assertThrows(NullPointerException.class, () -> Experiment.of(CASES).withRunTimeout(null));
        assertThrows(IllegalArgumentException.class, () -> Experiment.of(CASES).withRunTimeout(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> Experiment.of(CASES).withRunTimeout(Duration.ofNanos(999_999)));
    }

    @Test
    void aRunTimeoutStopsTheComparisonInsteadOfScoringIt() {
        RunFailedException failure = assertThrows(RunFailedException.class, () -> Experiment.of(CASES).withRuns(1)
                .withRunTimeout(Duration.ofMillis(100))
                .compare("old", "new", (c, version) -> {
                    if (version.equals("new") && c.id().equals("c-2")) {
                        Thread.sleep(60_000);
                    }
                }));

        assertEquals("candidate run 1 of 1 for case \"c-2\" took longer than 100 ms, the run timeout, so the "
                + "comparison stopped", failure.getMessage());
    }

    private static List<Case> cases(int count) {
        return IntStream.range(0, count)
                .mapToObj(i -> Case.of("c-" + i, "input " + i, Map.of("n", String.valueOf(i))))
                .toList();
    }

    private static int index(Case c) {
        return Integer.parseInt(c.expected("n"));
    }
}
