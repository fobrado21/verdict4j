package io.github.fobrado21.verdict4j.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.fobrado21.verdict4j.Comparison;
import io.github.fobrado21.verdict4j.ConfidenceInterval;
import io.github.fobrado21.verdict4j.Verdict;
import io.github.fobrado21.verdict4j.internal.Results.Entry;
import io.github.fobrado21.verdict4j.internal.Results.Outcome;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ResultsTest {

    private static final Entry BETTER = compared("a.Orders", "Orders", "better", 0.50, 1.00, 0.30, 0.70);
    private static final Entry WORSE = compared("a.Orders", "Orders", "worse", 0.90, 0.75, -0.25, -0.05);
    private static final Entry UNCLEAR = compared("a.Orders", "Orders", "unclear", 0.90, 0.85, -0.10, 0.025);
    private static final Entry SKIPPED = new Entry("a.Orders", "Orders", "skipped", Outcome.SKIPPED, null,
            "unchanged since origin/main at 6f763d6 (prompts/a.txt), so there's nothing to compare", false, 0, null, null);
    private static final Entry STOPPED = new Entry("a.Orders", "Orders", "stopped", Outcome.STOPPED, null,
            "run 2 of case c-1 on the candidate failed: timeout\nat line 2", false, 0, null, null);
    private static final List<Entry> ALL = List.of(BETTER, WORSE, UNCLEAR, SKIPPED, STOPPED);

    @Test
    void theBuildFailsOnTheVerdictsGiven() {
        assertEquals(List.of(WORSE, STOPPED), Results.failing(ALL, Set.of(Verdict.WORSE)));
        assertEquals(List.of(WORSE, UNCLEAR, STOPPED), Results.failing(ALL, Set.of(Verdict.WORSE, Verdict.CANT_TELL)));
    }

    // Reported, not enforced, unless asked: nothing fails, not even a comparison that stopped,
    // whose test has already failed.
    @Test
    void withNoVerdictsGivenNothingFails() {
        assertEquals(List.of(), Results.failing(ALL, Set.of()));
    }

    @Test
    void aSkippedComparisonNeverFails() {
        assertEquals(List.of(), Results.failing(List.of(SKIPPED), Set.of(Verdict.values())));
    }

    @Test
    void titlesUseTheSimpleNameUnlessTwoClassesShareIt() {
        Entry other = compared("b.Orders", "Orders", "better", 0.50, 1.00, 0.30, 0.70);
        Entry replies = compared("a.Replies", "Replies", "better", 0.50, 1.00, 0.30, 0.70);

        Map<Entry, String> titles = Results.titles(List.of(BETTER, WORSE, other, replies));

        assertEquals("a.Orders.better", titles.get(BETTER));
        assertEquals("a.Orders.worse", titles.get(WORSE));
        assertEquals("b.Orders.better", titles.get(other));
        assertEquals("Replies.better", titles.get(replies));
    }

    @Test
    void aLineSaysTheVerdictAndItsNumbersOrWhyThereIsNone() {
        assertEquals("better: 50.0% -> 100.0% of runs passed, +50.0 points, 95% interval +30.0 to +70.0",
                Results.line(BETTER));
        assertEquals("skipped: unchanged since origin/main at 6f763d6 (prompts/a.txt), so there's nothing to compare",
                Results.line(SKIPPED));
        assertEquals("stopped: run 2 of case c-1 on the candidate failed: timeout", Results.line(STOPPED));

        Entry scored = new Entry("a.Orders", "Orders", "scored", Outcome.COMPARED, null, null, true, 2,
                new Comparison(20, 3.0, 4.25, 1.25, new ConfidenceInterval(1.0, 1.5, 0.95), Verdict.BETTER), "section");
        assertEquals("better: 3.00 -> 4.25 average score, +1.25, 95% interval +1.00 to +1.50", Results.line(scored));
    }

    @Test
    void anEntryHoldsWhatItsOutcomeNeeds() {
        Comparison comparison = BETTER.comparison();
        assertThrows(IllegalArgumentException.class,
                () -> new Entry("a.X", "X", "m", Outcome.COMPARED, null, null, false, 1, comparison, null));
        assertThrows(IllegalArgumentException.class,
                () -> new Entry("a.X", "X", "m", Outcome.COMPARED, null, "why", false, 1, comparison, "section"));
        assertThrows(IllegalArgumentException.class,
                () -> new Entry("a.X", "X", "m", Outcome.SKIPPED, null, null, false, 0, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new Entry("a.X", "X", "m", Outcome.STOPPED, null, "why", false, 0, comparison, "section"));
    }

    // The plugin clears only what this recognises, so it must know every name verdict4j writes and
    // nothing else.
    @Test
    void knowsTheFilesVerdict4jWrites() {
        assertEquals(true, Results.written(Results.fileName(BETTER)));
        assertEquals(true, Results.written("Orders.better-0123456789ab.json"));
        assertEquals(true, Results.written("Orders.better-0123456789ab.json.4417293.tmp"));
        assertEquals(false, Results.written("notes.json"));
        assertEquals(false, Results.written(".prepared"));
        assertEquals(false, Results.written("Orders.better-0123456789AB.json"));
        assertEquals(false, Results.written("Orders.better-0123456789ab.jsonx"));
        assertEquals(false, Results.written("-0123456789ab.json"));
    }

    // A Kotlin test can name a method `is it "fast"? yes|no`, which Windows can't have in a file name.
    @Test
    void aFileNameHoldsOnlyCharactersEveryFileSystemTakes() {
        Entry kotlin = new Entry("a.Orders", "Orders", "is it \"fast\"? yes|no *", Outcome.SKIPPED, null, "why", false,
                0, null, null);
        Entry plain = new Entry("a.Orders", "Orders", "is_it__fast___yes_no__", Outcome.SKIPPED, null, "why", false,
                0, null, null);

        String name = Results.fileName(kotlin);

        assertEquals(true, name.matches("Orders\\.is_it__fast___yes_no__-[0-9a-f]{12}\\.json"), name);
        assertEquals(false, name.equals(Results.fileName(plain)));
        assertEquals(true, Results.written(name));
    }

    @Test
    void registeringTwiceIsRefused() {
        Results.line(BETTER);
        assertThrows(IllegalStateException.class, () -> Results.register(null));
    }

    private static Entry compared(String className, String simpleName, String method, double baseline,
            double candidate, double lower, double upper) {
        ConfidenceInterval interval = new ConfidenceInterval(lower, upper, 0.95);
        Comparison comparison = new Comparison(20, baseline, candidate, candidate - baseline, interval,
                Verdict.of(interval));
        return new Entry(className, simpleName, method, Outcome.COMPARED, null, null, false, 3, comparison, "section\n");
    }
}
