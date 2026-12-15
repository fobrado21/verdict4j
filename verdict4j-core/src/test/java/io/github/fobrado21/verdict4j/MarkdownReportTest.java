package io.github.fobrado21.verdict4j;

import static io.github.fobrado21.verdict4j.Checks.check;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
                | Second\\.better | 50.0% | 100.0% | +50.0 |"""), markdown);
        assertTrue(markdown.contains("""
                | First\\.same | 100.0% | 100.0% | +0.0 | +0.0 to +0.0 (95%) | ⚪ can't tell yet |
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

                ## Orders\\.same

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

        // Our own words aren't escaped; the case id and the reason, which come from outside, are.
        assertTrue(markdown.contains("\n> **Warning:** every run failed on both sides, so the test itself is probably "
                + "broken. First failure (c\\-0): misspelt expected value\n"), markdown);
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

                | Case | Baseline | Candidate | Why the candidate failed (first time) |
                |---|---:|---:|---|
                | c\\-1 | 2/2 | 0/2 | expected the answer to contain \\"order 1\\"\\. Answer\\: \\"Sorry\\.\\" |
                """), markdown);
        assertEquals(1, count(markdown, "Cases that got worse"), "only the worse comparison lists them");
    }

    @Test
    void tablesEveryCaseInACollapsedSection() {
        String markdown = MarkdownReport.render(Map.of("Orders.better", better()));

        assertTrue(markdown.contains("""
                <details>
                <summary>All 20 cases</summary>

                | Case | Baseline | Candidate | Why the candidate failed (first time) |
                |---|---:|---:|---|
                | c\\-0 | 3/3 | 3/3 |  |
                | c\\-1 | 0/3 | 3/3 |  |
                """), markdown);
        assertTrue(markdown.contains("| c\\-19 | 0/3 | 3/3 |  |\n\n</details>\n"), markdown);
    }

    // The report quotes model answers, which nobody controls, and Phase 3 posts it on pull requests.
    // Whatever a model writes must show up as plain text: no images, links, HTML or broken tables.
    @Test
    void escapesEverythingAModelWrote() {
        String nasty = "<img src=x onerror=alert(1)> [click](http://evil.example) www.evil.example **bold** `code` "
                + "| pipe\nnew line &amp; #heading";
        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare("old", "new", (c, version) -> {
            if (version.equals("new") && c.id().equals("c-5")) {
                throw new AssertionError(nasty);
            }
        });

        String markdown = MarkdownReport.render(Map.of("Orders.nasty", result));

        // The escaped form "\\<img" is plain text; only a "<" with no backslash before it would be HTML.
        assertFalse(java.util.regex.Pattern.compile("(?<!\\\\)<img").matcher(markdown).find(), markdown);
        assertFalse(markdown.contains("](http"), markdown);
        assertFalse(markdown.contains("www.evil"), markdown);
        assertFalse(markdown.contains("**bold**"), markdown);
        assertFalse(markdown.contains("&amp;"), markdown);
        String row = markdown.lines().filter(line -> line.startsWith("| c\\-5 |")).findFirst().orElseThrow();
        assertEquals(5, unescapedPipes(row), row);
        assertTrue(row.contains("\\<img src\\=x onerror\\=alert\\(1\\)\\> \\[click\\]\\(http\\:"), row);
        assertTrue(row.contains("\\| pipe new line \\&amp\\; \\#heading |"), row);
    }

    @Test
    void saysWhenNothingRan() {
        assertEquals("# verdict4j report\n\nNo comparisons ran.\n", MarkdownReport.render(Map.of()));
    }

    @Test
    void refusesMissingResults() {
        assertThrows(NullPointerException.class, () -> MarkdownReport.render(null));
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
