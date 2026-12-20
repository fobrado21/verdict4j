package io.github.fobrado21.verdict4j;

import static io.github.fobrado21.verdict4j.Checks.check;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.fobrado21.verdict4j.internal.Results;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class MarkdownReportTest {

    private static final List<Case> CASES = IntStream.range(0, 20)
            .mapToObj(i -> Case.of("c-" + i, "input " + i, Map.of("n", String.valueOf(i))))
            .toList();

    @Test
    void startsWithAnOverviewOfEveryComparisonInTheOrderGiven() {
        Map<String, ExperimentResult> results = new LinkedHashMap<>();
        results.put("Second.better", better());
        results.put("First.same", same());

        String markdown = MarkdownReport.render(results);

        assertTrue(markdown.startsWith("""
                # verdict4j report

                | Comparison | Baseline | Candidate | Change | Interval | Verdict |
                |---|---:|---:|---:|---|---|
                | `Second.better` | 50.0% | 100.0% | +50.0 |"""), markdown);
        assertTrue(markdown.contains("""
                | `First.same` | 100.0% | 100.0% | +0.0 | +0.0 to +0.0 (95%) | ⚪ can't tell yet |
                """), markdown);
        assertTrue(markdown.contains("| ✅ better |\n"), markdown);
        assertTrue(markdown.contains("""

                Pass rates are the share of runs that passed, and changes are in percentage points. A verdict \
                needs the whole interval on one side of zero.
                """), markdown);
    }

    @Test
    void givesEachComparisonASectionWithItsNumbers() {
        String markdown = MarkdownReport.render(Map.of("Orders.same", same()));

        assertTrue(markdown.contains("""

                ## `Orders.same`

                ⚪ **can't tell yet**: 100.0% → 100.0% of runs passed (+0.0 points, 95% interval +0.0 to +0.0), \
                on 20 cases with 3 runs each.
                """), markdown);
    }

    @Test
    void addsTheNoteWhenNoCaseVaried() {
        String markdown = MarkdownReport.render(Map.of("Orders.same", same()));

        assertTrue(markdown.contains("\n> **Note:** every case gave the same result on all 3 runs, on both sides: "
                + "1 run per case would have given this result with 3 times fewer calls\n"), markdown);
    }

    @Test
    void addsTheWarningWhenEveryRunFailed() {
        ExperimentResult broken = Experiment.of(CASES).withRuns(2).compare("old", "new", (c, version) -> {
            throw new AssertionError("misspelt expected value");
        });

        String markdown = MarkdownReport.render(Map.of("Orders.broken", broken));

        // Our own words are plain; the case id and the reason, which come from outside, are code.
        assertTrue(markdown.contains("\n> **Warning:** every run failed on both sides, so the test itself is probably "
                + "broken. First failure (`c-0`): `misspelt expected value`\n"), markdown);
        assertFalse(markdown.contains("**Note:**"), markdown);
    }

    @Test
    void listsTheCasesThatGotWorseOnlyUnderWorse() {
        ExperimentResult worse = Experiment.of(CASES).withRuns(2).compare("old", "new", (c, version) -> {
            int i = Integer.parseInt(c.expected("n"));
            if (version.equals("new") && i % 2 == 1) {
                check("Sorry.").contains("order " + i);
            }
        });

        String markdown = MarkdownReport.render(Map.of("Orders.worse", worse, "Orders.better", better()));

        assertEquals(Verdict.WORSE, worse.comparison().verdict());
        assertTrue(markdown.contains("""
                Cases that got worse, most first:

                | Case | Baseline | Candidate | Why the baseline failed (first time) | Why the candidate failed (first time) |
                |---|---:|---:|---|---|
                | `c-1` | 2/2 | 0/2 |  | `expected the answer to contain "order 1". Answer: "Sorry."` |
                """), markdown);
        assertEquals(1, count(markdown, "Cases that got worse"), "only the worse comparison lists them");
    }

    // A field trial's candidate won, and nothing in the report said why the baseline had failed:
    // under "better", that's what the change fixed.
    @Test
    void listsTheCasesThatGotBetterWithWhyTheBaselineFailed() {
        String markdown = MarkdownReport.render(Map.of("Orders.better", better(), "Orders.same", same()));

        assertTrue(markdown.contains("""
                Cases that got better, most first:

                | Case | Baseline | Candidate | Why the baseline failed (first time) | Why the candidate failed (first time) |
                |---|---:|---:|---|---|
                | `c-1` | 0/3 | 3/3 | `odd cases fail on the old version` |  |
                | `c-3` | 0/3 | 3/3 | `odd cases fail on the old version` |  |
                """), markdown);
        assertEquals(1, count(markdown, "Cases that got better"), "only the better comparison lists them");
        assertEquals(0, count(markdown, "Cases that got worse"), markdown);
    }

    @Test
    void tablesEveryCaseInACollapsedSection() {
        String markdown = MarkdownReport.render(Map.of("Orders.better", better()));

        assertTrue(markdown.contains("""
                <details>
                <summary>All 20 cases</summary>

                | Case | Baseline | Candidate | Why the baseline failed (first time) | Why the candidate failed (first time) |
                |---|---:|---:|---|---|
                | `c-0` | 3/3 | 3/3 |  |  |
                | `c-1` | 0/3 | 3/3 | `odd cases fail on the old version` |  |
                """), markdown);
        assertTrue(markdown.contains("| `c-19` | 0/3 | 3/3 | `odd cases fail on the old version` |  |\n\n</details>\n"),
                markdown);
    }

    // The report quotes model answers, which nobody controls, and Phase 3 posts it on pull requests.
    // Backslashes aren't enough there: GitHub still turned "@name", "#1" and email addresses into
    // live mentions and links (checked through its Markdown API). Inside a code span it does none of
    // that, and HTML stays literal, so everything from outside goes into one.
    @Test
    void putsEverythingAModelWroteInACodeSpan() {
        String nasty = "<img src=x onerror=alert(1)> [click](http://evil.example) @someone #1 a@b.example `code` "
                + "| pipe\nnew line";
        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare("old", "new", (c, version) -> {
            if (version.equals("new") && c.id().equals("c-5")) {
                throw new AssertionError(nasty);
            }
        });

        String markdown = MarkdownReport.render(Map.of("Orders.nasty", result));

        String row = markdown.lines().filter(line -> line.startsWith("| `c-5` |")).findFirst().orElseThrow();
        assertEquals("| `c-5` | 1/1 | 0/1 |  | ``<img src=x onerror=alert(1)> [click](http://evil.example) @someone #1 "
                + "a@b.example `code` \\| pipe new line`` |", row);
        assertEquals(6, unescapedPipes(row), row);
    }

    @Test
    void codeSpansOutlastTheBackticksInside() {
        assertEquals("`plain`", MarkdownReport.code("plain"));
        assertEquals("``a ` b``", MarkdownReport.code("a ` b"));
        assertEquals("```a `` b```", MarkdownReport.code("a `` b"));
        assertEquals("`` `starts ``", MarkdownReport.code("`starts"));
        assertEquals("`one two`", MarkdownReport.code("one\ntwo"));
        assertEquals("", MarkdownReport.code(""));
    }

    // A table cell ends at a pipe, even inside a code span, unless the pipe has a backslash. The
    // cell takes the backslash away again, so the reader sees the text as it was.
    @Test
    void escapesPipesOnlyInsideATable() {
        assertEquals("`a | b`", MarkdownReport.code("a | b"));
        assertEquals("`a \\| b`", MarkdownReport.cell("a | b"));
        assertEquals("`a \\\\| b`", MarkdownReport.cell("a \\| b"));
    }

    // AssertJ and JUnit messages can be long diffs; a pull request comment has a size limit.
    @Test
    void capsLongReasons() {
        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare("old", "new", (c, version) -> {
            if (version.equals("new") && c.id().equals("c-5")) {
                throw new AssertionError("x".repeat(1_000));
            }
        });

        String row = MarkdownReport.render(Map.of("A.long", result)).lines()
                .filter(line -> line.startsWith("| `c-5` |")).findFirst().orElseThrow();

        assertEquals("| `c-5` | 1/1 | 0/1 |  | `" + "x".repeat(300) + "…` |", row);
    }

    // Same numbers and wording as the summary. Dollars are escaped: on GitHub two of them in one
    // line can turn into LaTeX math.
    @Test
    void tablesLatencyTokensAndCostPerAnswer() {
        Model model = request -> ModelResponse.of("answer", request.systemPrompt().length() + 20, 10);
        Price price = Price.usdPerMillionTokens(0.15, 0.60);
        ExperimentResult result = Experiment.of(CASES).withRuns(5).compare(
                PromptUnderTest.of("You help with orders.", model.withPrice(price)),
                PromptUnderTest.of("You help with orders. Always repeat the order number.", model.withPrice(price)),
                (c, version) -> version.run(c.input()));

        String markdown = MarkdownReport.render(Map.of("Orders.cost", result));

        assertTrue(markdown.contains("""

                | Per answer | Baseline | Candidate | Change |
                |---|---:|---:|---|
                | Tokens in | 41 | 73 | +78% |
                | Tokens out | 10 | 10 | +0.0% |
                | Cost | \\$0.000012 | \\$0.000017 | +40% |

                Spent \\$0.0029 on 200 answers.
                """), markdown);
    }

    @Test
    void saysWhatWasntMeasuredAndWhy() {
        Model model = request -> ModelResponse.of("answer", 30, 10);
        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare(
                PromptUnderTest.of("a", model), PromptUnderTest.of("b", model),
                (c, version) -> {
                    if (!c.id().equals("c-0")) {
                        version.run(c.input());
                    }
                });

        String markdown = MarkdownReport.render(Map.of("Orders.partial", result));

        assertTrue(markdown.contains(
                "\n> **Not measured:** latency: 2 of 40 runs made no call through PromptUnderTest.run.\n"), markdown);
        assertTrue(markdown.contains("\n> **Not measured:** tokens: 2 of 40 runs came without token counts.\n"),
                markdown);
        assertFalse(markdown.contains("Per answer"), markdown);
    }

    @Test
    void saysWhenNothingRan() {
        assertEquals("# verdict4j report\n\nNo comparisons ran.\n", MarkdownReport.render(Map.of()));
    }

    @Test
    void refusesMissingResults() {
        assertThrows(NullPointerException.class, () -> MarkdownReport.render(null));
    }

    // The Maven plugin's report, gathered from results files, reads exactly as the one a single JVM
    // writes from its results.
    @Test
    void readsTheSameGatheredFromResultsFiles() {
        Map<String, ExperimentResult> results = new LinkedHashMap<>();
        results.put("Orders.better", better());
        results.put("Orders.same", same());

        String gathered = MarkdownReport.renderEntries(List.of(
                Results.compared(Orders.class, "same", results.get("Orders.same"), null),
                Results.compared(Orders.class, "better", results.get("Orders.better"), null)));

        assertEquals(MarkdownReport.render(results), gathered);
    }

    @Test
    void listsWhatStoppedOrWasSkippedAfterTheOverview() {
        String markdown = MarkdownReport.renderEntries(List.of(
                Results.compared(Orders.class, "better", better(), null),
                Results.skipped(Orders.class, "skipped", "unchanged since `origin/main` at 6f763d6 (prompts/a.txt)", null),
                Results.stopped(Orders.class, "stopped", "run 2 failed: <b>@someone</b> | x\nsecond line", null)));

        assertTrue(markdown.contains("""
                A verdict needs the whole interval on one side of zero.

                Stopped before a verdict:

                | Comparison | Why |
                |---|---|
                | `Orders.stopped` | `run 2 failed: <b>@someone</b> \\| x second line` |

                Skipped:

                | Comparison | Why |
                |---|---|
                | `Orders.skipped` | ``unchanged since `origin/main` at 6f763d6 (prompts/a.txt)`` |

                ## `Orders.better`
                """), markdown);
        assertEquals(1, count(markdown, "\n## "), markdown);
    }

    @Test
    void saysWhenNothingRanButSomeWereSkipped() {
        String markdown = MarkdownReport.renderEntries(List.of(Results.skipped(Orders.class, "a", "why", null)));

        assertEquals("""
                # verdict4j report

                No comparisons ran.

                Skipped:

                | Comparison | Why |
                |---|---|
                | `Orders.a` | `why` |
                """, markdown);
    }

    @Test
    void namesTheBaselineAComparisonTookFromGit() {
        String markdown = MarkdownReport.renderEntries(List.of(Results.compared(Orders.class, "better", better(),
                "origin/main at 6f763d6 (the merge base; the tip is 89abcde)")));

        assertTrue(markdown.contains("""
                ## `Orders.better`

                Baseline: the candidate with its files at `origin/main at 6f763d6 (the merge base; the tip is 89abcde)`.

                ✅ **better**: 50.0% → 100.0%"""), markdown);
    }

    @Test
    void sortsGatheredComparisonsByTitleAndTellsSharedSimpleNamesApart() {
        String markdown = MarkdownReport.renderEntries(List.of(
                Results.compared(Replies.class, "better", better(), null),
                Results.compared(Orders.class, "same", same(), null),
                Results.compared(Elsewhere.Orders.class, "same", same(), null)));

        int elsewhere = markdown.indexOf("| `io.github.fobrado21.verdict4j.MarkdownReportTest$Elsewhere$Orders.same` |");
        int orders = markdown.indexOf("| `io.github.fobrado21.verdict4j.MarkdownReportTest$Orders.same` |");
        int replies = markdown.indexOf("| `Replies.better` |");
        // Plain string order, as before: capitals first.
        assertTrue(replies > 0 && elsewhere > replies && orders > elsewhere, markdown);
    }

    // For a pull request comment: the overview, what stopped or was skipped, and where git
    // baselines came from; no title, and no section with every case.
    @Test
    void aSummaryIsTheOverviewWithoutSections() {
        List<Results.Entry> entries = List.of(
                Results.compared(Orders.class, "better", better(), "origin/main at 6f763d6"),
                Results.compared(Orders.class, "same", same(), null),
                Results.skipped(Orders.class, "skipped", "unchanged since origin/main at 6f763d6 (prompts/a.txt)",
                        "origin/main at 6f763d6"),
                Results.stopped(Orders.class, "stopped", "run 2 failed", null));

        String summary = MarkdownReport.renderSummary(entries);
        String full = MarkdownReport.renderEntries(entries);

        assertTrue(summary.startsWith("| Comparison | Baseline | Candidate | Change | Interval | Verdict |\n"), summary);
        assertTrue(summary.contains("""
                A verdict needs the whole interval on one side of zero.

                Baselines from git: `origin/main at 6f763d6`.

                Stopped before a verdict:
                """), summary);
        assertTrue(summary.endsWith("| `Orders.skipped` | `unchanged since origin/main at 6f763d6 (prompts/a.txt)` |\n"),
                summary);
        assertFalse(summary.contains("\n## "), summary);
        assertFalse(summary.contains("<details>"), summary);
        // Everything in it is in the full report, but the line naming the baselines.
        assertEquals(full.substring("# verdict4j report\n\n".length(), full.indexOf("\n## ")),
                summary.replace("\nBaselines from git: `origin/main at 6f763d6`.\n", ""));
    }

    @Test
    void aSummarySaysWhenNothingRan() {
        assertEquals("No comparisons ran.\n", MarkdownReport.renderSummary(List.of()));
    }

    static final class Orders {}

    static final class Replies {}

    static final class Elsewhere {
        static final class Orders {}
    }

    private static ExperimentResult better() {
        return Experiment.of(CASES).withRuns(3).compare("old", "new", (c, version) -> {
            if (version.equals("old") && Integer.parseInt(c.expected("n")) % 2 == 1) {
                throw new AssertionError("odd cases fail on the old version");
            }
        });
    }

    private static ExperimentResult same() {
        return Experiment.of(CASES).withRuns(3).compare("old", "new", (c, version) -> { });
    }

    private static int count(String text, String part) {
        return text.split(java.util.regex.Pattern.quote(part), -1).length - 1;
    }

    private static int unescapedPipes(String line) {
        int pipes = 0;
        for (int i = 0; i < line.length(); i++) {
            if (line.charAt(i) == '|' && (i == 0 || line.charAt(i - 1) != '\\')) {
                pipes++;
            }
        }
        return pipes;
    }
}
