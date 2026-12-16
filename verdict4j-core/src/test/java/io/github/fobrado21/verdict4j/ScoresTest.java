package io.github.fobrado21.verdict4j;

import static io.github.fobrado21.verdict4j.Checks.check;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Comparisons that score each run with a number, a 1-5 judge score say, instead of passing or failing. */
class ScoresTest {

    private static final List<Case> CASES = IntStream.range(0, 20)
            .mapToObj(i -> Case.of("c-" + i, "input " + i, Map.of("n", String.valueOf(i))))
            .toList();

    /** Scores each case's runs in turn from {@code scores}: the first run gets the first, and so on. */
    private static CaseScore<String> byRun(Map<String, int[]> baseline, Map<String, int[]> candidate) {
        Map<String, AtomicInteger> asked = new ConcurrentHashMap<>();
        return (c, version) -> {
            int[] scores = (version.equals("old") ? baseline : candidate).get(c.id());
            int call = asked.computeIfAbsent(version + c.id(), key -> new AtomicInteger()).getAndIncrement();
            return scores[call % scores.length];
        };
    }

    private static Map<String, int[]> every(int... scores) {
        Map<String, int[]> all = new LinkedHashMap<>();
        CASES.forEach(c -> all.put(c.id(), scores));
        return all;
    }

    @Test
    void comparesTheAverageScore() {
        ExperimentResult result = Experiment.of(CASES).withRuns(2)
                .compareScores("old", "new", byRun(every(3, 4), every(4, 4)));

        assertTrue(result.scored());
        assertEquals(3.5, result.comparison().baselineMean(), 1e-12);
        assertEquals(4.0, result.comparison().candidateMean(), 1e-12);
        assertEquals(Verdict.BETTER, result.comparison().verdict());
        assertTrue(result.summary().startsWith("""
                20 cases, 2 runs each
                baseline   3.50 average score
                candidate  4.00 average score
                change     +0.50, 95% interval +0.50 to +0.50
                verdict    better"""), result.summary());
        assertFalse(result.summary().contains("of runs passed"), result.summary());
        assertFalse(result.summary().contains("350"), "a 3.5 average isn't 350%: " + result.summary());
    }

    @Test
    void everyCaseHasItsAverageOnBothSides() {
        ExperimentResult result = Experiment.of(CASES).withRuns(2)
                .compareScores("old", "new", byRun(every(3, 4), every(5, 4)));

        CaseResult first = result.cases().get(0);
        assertEquals(3.5, first.baselineMean(), 1e-12);
        assertEquals(4.5, first.candidateMean(), 1e-12);
        assertEquals(List.of(), first.baselineFailures());
        IllegalStateException e = assertThrows(IllegalStateException.class, first::baselinePassed);
        assertTrue(e.getMessage().contains("baselineMean()"), e.getMessage());
        assertThrows(IllegalStateException.class, first::candidatePassed);
    }

    @Test
    void aPassFailResultHasItsPassRatesAsAverages() {
        ExperimentResult result = Experiment.of(CASES).withRuns(4).compare("old", "new", (c, version) -> {
            if (version.equals("old") && c.id().equals("c-0")) {
                throw new AssertionError("nope");
            }
        });

        assertFalse(result.scored());
        assertEquals(0.0, result.cases().get(0).baselineMean());
        assertEquals(1.0, result.cases().get(0).candidateMean());
        assertEquals(4, result.cases().get(0).candidatePassed());
    }

    // Scores that move between runs say nothing about extra runs being wasted.
    @Test
    void addsNoNoteWhenScoresVaryBetweenRuns() {
        ExperimentResult result = Experiment.of(CASES).withRuns(3)
                .compareScores("old", "new", byRun(every(3, 4, 3), every(4, 5, 4)));

        assertFalse(result.summary().contains("note"), result.summary());
        assertFalse(result.everyRunFailed(), "a scored run can't fail");
    }

    @Test
    void notesWhenEveryCaseGotTheSameScoreOnEveryRun() {
        Map<String, int[]> baseline = new LinkedHashMap<>();
        Map<String, int[]> candidate = new LinkedHashMap<>();
        CASES.forEach(c -> {
            int n = Integer.parseInt(c.expected("n"));
            baseline.put(c.id(), new int[] {1 + n % 5});
            candidate.put(c.id(), new int[] {1 + (n + 1) % 5});
        });

        ExperimentResult result = Experiment.of(CASES).withRuns(3).compareScores("old", "new", byRun(baseline, candidate));

        assertTrue(result.summary().contains("\nnote       every case gave the same score on all 3 runs, on both sides: "
                + "1 run per case would have given this result with 3 times fewer calls"), result.summary());
    }

    // A scorer that gives everything the same score usually isn't scoring at all: a judge whose
    // replies all parse to one number, say.
    @Test
    void warnsWhenEveryRunGotTheSameScore() {
        ExperimentResult result = Experiment.of(CASES).withRuns(2).compareScores("old", "new", byRun(every(5), every(5)));

        assertTrue(result.summary().contains(
                "\nwarning    every run on both sides scored 5.00, so the scorer probably isn't telling answers apart"),
                result.summary());
        assertFalse(result.summary().contains("note"), result.summary());
    }

    @Test
    void listsTheCasesThatGotWorseUnderWorse() {
        Map<String, int[]> candidate = every(4);
        candidate.put("c-3", new int[] {2});
        candidate.put("c-7", new int[] {3});
        Map<String, int[]> baseline = every(5);

        ExperimentResult result = Experiment.of(CASES).withRuns(2).compareScores("old", "new", byRun(baseline, candidate));

        assertEquals(Verdict.WORSE, result.comparison().verdict());
        assertTrue(result.summary().contains("\ngot worse  c-3: 5.00 -> 2.00 average score"), result.summary());
        assertTrue(result.summary().contains("\n           c-7: 5.00 -> 3.00 average score"), result.summary());
    }

    // CLAUDE.md: in a scored run a failed check stops the comparison rather than counting as a
    // score. Users will put a check beside the score, so the message says why.
    @Test
    void aFailedCheckInAScoredRunStopsAndSaysWhy() {
        RunFailedException e = assertThrows(RunFailedException.class, () -> Experiment.of(CASES)
                .compareScores("old", "new", (c, version) -> {
                    check("Sorry.").contains("order");
                    return 5;
                }));

        assertTrue(e.getMessage().contains("a failed check in a scored run"), e.getMessage());
        assertTrue(e.getCause() instanceof AssertionError);
    }

    @Test
    void aScoreThatIsntANumberStops() {
        assertThrows(RunFailedException.class,
                () -> Experiment.of(CASES).compareScores("old", "new", (c, version) -> Double.NaN));
    }

    @Test
    void aScoredRunStillReportsTokensAndCost() {
        Model model = request -> ModelResponse.of("answer", 30, 10);
        Price price = Price.usdPerMillionTokens(1, 1);

        ExperimentResult result = Experiment.of(CASES).withRuns(2).compareScores(
                PromptUnderTest.of("a", model.withPrice(price)), PromptUnderTest.of("b", model.withPrice(price)),
                (c, version) -> version.run(c.input()).length());

        assertEquals(40 / 1e6, result.costUsd().orElseThrow().baseline(), 1e-15);
    }

    // A pass/fail metric and a scored one on the same versions: one set of calls.
    @Test
    void aScoredMetricSharesTheCacheWithAPassFailOne() {
        AtomicInteger calls = new AtomicInteger();
        Model model = request -> {
            calls.incrementAndGet();
            return ModelResponse.of("Order " + request.userMessage());
        };
        PromptUnderTest before = PromptUnderTest.of("a", model);
        PromptUnderTest after = PromptUnderTest.of("b", model);
        ResponseCache cache = ResponseCache.inMemory();

        Experiment.of(CASES).withRuns(2).withCache(cache).compare(before, after, (c, v) -> check(v.run(c.input())).contains("Order"));
        Experiment.of(CASES).withRuns(2).withCache(cache).compareScores(before, after, (c, v) -> v.run(c.input()).length());

        assertEquals(CASES.size() * 2 * 2, calls.get());
    }

    @Test
    void rendersScoresBesidePassRatesInOneReport() {
        ExperimentResult scored = Experiment.of(CASES).withRuns(2).compareScores("old", "new", byRun(every(3, 4), every(4, 4)));
        ExperimentResult passFail = Experiment.of(CASES).withRuns(2).compare("old", "new", (c, version) -> { });
        Map<String, ExperimentResult> results = new LinkedHashMap<>();
        results.put("Orders.tone", scored);
        results.put("Orders.passes", passFail);

        String markdown = MarkdownReport.render(results);

        assertTrue(markdown.contains("| `Orders.tone` | 3.50 | 4.00 | +0.50 |"), markdown);
        assertTrue(markdown.contains("| `Orders.passes` | 100.0% | 100.0% | +0.0 |"), markdown);
        assertTrue(markdown.contains("Pass rates are the share of runs that passed, and their changes are in percentage "
                + "points. Scores are averages per run, and their changes are in the score's own units."), markdown);
        assertTrue(markdown.contains("✅ **better**: 3.50 → 4.00 average score (+0.50, 95% interval +0.50 to +0.50), "
                + "on 20 cases with 2 runs each."), markdown);
        assertTrue(markdown.contains("""
                | Case | Baseline | Candidate |
                |---|---:|---:|
                | `c-0` | 3.50 | 4.00 |
                """), markdown);
        String scoredSection = markdown.substring(markdown.indexOf("## `Orders.tone`"), markdown.indexOf("## `Orders.passes`"));
        assertFalse(scoredSection.contains("2/2"), "scored cases have no pass counts: " + scoredSection);
    }

    @Test
    void aPassFailOnlyReportKeepsItsLegend() {
        String markdown = MarkdownReport.render(Map.of("Orders.passes",
                Experiment.of(CASES).withRuns(2).compare("old", "new", (c, version) -> { })));

        assertTrue(markdown.contains("\nPass rates are the share of runs that passed, and changes are in percentage points. "
                + "A verdict needs the whole interval on one side of zero.\n"), markdown);
    }
}
