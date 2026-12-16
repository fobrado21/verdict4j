package io.github.fobrado21.verdict4j;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Turns comparisons into one Markdown document, for a file, a CI job summary or a pull request
 * comment. An overview table comes first, then a section per comparison with its numbers, any
 * note or warning, the cases that got worse (under a "worse" verdict) and every case in a
 * collapsed table.
 *
 * <p>Titles, case ids and failure reasons come from outside, and failure reasons quote what the
 * model answered, which nobody controls. All of it goes into code spans, so it shows up as plain
 * text: never as an image, a link, HTML, a GitHub mention or issue link, or a broken table.
 */
public final class MarkdownReport {

    private static final int WORSE_CASES_LISTED = 20;
    private static final int REASON_LIMIT = 300;
    private static final String CASE_TABLE_HEADER = """
            | Case | Baseline | Candidate | Why the candidate failed (first time) |
            |---|---:|---:|---|
            """;

    private MarkdownReport() {}

    /**
     * Renders the comparisons, in the map's order.
     *
     * @param results each comparison by its title, usually {@code TestClass.method}
     */
    public static String render(Map<String, ExperimentResult> results) {
        Objects.requireNonNull(results, "results");
        StringBuilder md = new StringBuilder("# verdict4j report\n\n");
        if (results.isEmpty()) {
            return md.append("No comparisons ran.\n").toString();
        }
        md.append("| Comparison | Baseline | Candidate | Change | Interval | Verdict |\n");
        md.append("|---|---:|---:|---:|---|---|\n");
        results.forEach((title, result) -> {
            Comparison comparison = result.comparison();
            md.append("| ").append(cell(title))
                    .append(" | ").append(ExperimentResult.percent(comparison.baselineMean()))
                    .append(" | ").append(ExperimentResult.percent(comparison.candidateMean()))
                    .append(" | ").append(ExperimentResult.points(comparison.difference()))
                    .append(" | ").append(interval(comparison.interval())).append(" (").append(level(comparison)).append(")")
                    .append(" | ").append(marker(comparison.verdict())).append(' ')
                    .append(ExperimentResult.words(comparison.verdict()))
                    .append(" |\n");
        });
        md.append("\nPass rates are the share of runs that passed, and changes are in percentage points. ")
                .append("A verdict needs the whole interval on one side of zero.\n");
        results.forEach((title, result) -> section(md, title, result));
        return md.toString();
    }

    private static void section(StringBuilder md, String title, ExperimentResult result) {
        Comparison comparison = result.comparison();
        int runs = result.runs();
        md.append("\n## ").append(code(title)).append("\n\n")
                .append(marker(comparison.verdict())).append(" **").append(ExperimentResult.words(comparison.verdict()))
                .append("**: ").append(ExperimentResult.percent(comparison.baselineMean())).append(" → ")
                .append(ExperimentResult.percent(comparison.candidateMean())).append(" of runs passed (")
                .append(ExperimentResult.points(comparison.difference())).append(" points, ").append(level(comparison))
                .append(" interval ").append(interval(comparison.interval())).append("), on ")
                .append(result.cases().size()).append(" cases with ").append(runs).append(runs == 1 ? " run" : " runs")
                .append(" each.\n");
        measures(md, result);

        if (result.everyRunFailed() && !result.cases().isEmpty()) {
            CaseResult first = result.cases().get(0);
            md.append("\n> **Warning:** ").append(ExperimentResult.BROKEN_TEST)
                    .append(" First failure (").append(code(first.testCase().id())).append("): ")
                    .append(code(cap(ExperimentResult.firstReason(first.baselineFailures())))).append('\n');
        } else if (result.runsAddedNothing()) {
            md.append("\n> **Note:** ").append(result.runsAddedNothingNote()).append('\n');
        }

        // Only under "worse": at a high pass rate a case or two always loses a run, so elsewhere
        // this list would be noise. Every case is still in the collapsed table below.
        List<CaseResult> worse = comparison.verdict() == Verdict.WORSE ? result.casesThatGotWorse() : List.of();
        if (!worse.isEmpty()) {
            md.append("\nCases that got worse, most first:\n\n").append(CASE_TABLE_HEADER);
            worse.stream().limit(WORSE_CASES_LISTED).forEach(c -> row(md, c, runs));
            if (worse.size() > WORSE_CASES_LISTED) {
                md.append("\nAnd ").append(worse.size() - WORSE_CASES_LISTED).append(" more.\n");
            }
        }

        md.append("\n<details>\n<summary>All ").append(result.cases().size()).append(" cases</summary>\n\n")
                .append(CASE_TABLE_HEADER);
        result.cases().forEach(c -> row(md, c, runs));
        md.append("\n</details>\n");
    }

    // Latency, tokens and cost per answer, with the summary's numbers and wording. All of it is our
    // own text, so nothing needs a code span; only dollars are escaped, since on GitHub two of them
    // in one line can turn into LaTeX math.
    private static void measures(StringBuilder md, ExperimentResult result) {
        List<ExperimentResult.MeasureRow> rows = result.measureRows();
        if (!rows.isEmpty()) {
            md.append("\n| Per answer | Baseline | Candidate | Change |\n|---|---:|---:|---|\n");
            for (ExperimentResult.MeasureRow row : rows) {
                md.append("| ").append(capitalized(row.name()))
                        .append(" | ").append(dollars(row.baseline()))
                        .append(" | ").append(dollars(row.candidate()))
                        .append(" | ").append(dollars(row.change())).append(" |\n");
            }
        }
        result.spent().ifPresent(spent -> md.append("\nSpent ").append(dollars(spent)).append(".\n"));
        result.fromCache().ifPresent(cached -> md.append("\n").append(capitalized(cached)).append(".\n"));
        for (String[] missing : result.notMeasured()) {
            md.append("\n> **Not measured:** ").append(missing[0]).append(": ").append(missing[1]).append(".\n");
        }
        if (result.latencyIncludesWaiting()) {
            md.append("\n> **Note:** ").append(capitalized(result.waitingNote())).append(".\n");
        }
    }

    private static String capitalized(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    private static String dollars(String text) {
        return text.replace("$", "\\$");
    }

    private static void row(StringBuilder md, CaseResult c, int runs) {
        md.append("| ").append(cell(c.testCase().id()))
                .append(" | ").append(c.baselinePassed()).append('/').append(runs)
                .append(" | ").append(c.candidatePassed()).append('/').append(runs)
                .append(" | ").append(c.candidateFailures().isEmpty() ? "" : cell(cap(c.candidateFailures().get(0))))
                .append(" |\n");
    }

    private static String interval(ConfidenceInterval interval) {
        return ExperimentResult.points(interval.lower()) + " to " + ExperimentResult.points(interval.upper());
    }

    private static String level(Comparison comparison) {
        return Math.round(comparison.interval().level() * 100) + "%";
    }

    private static String marker(Verdict verdict) {
        return switch (verdict) {
            case BETTER -> "✅";
            case WORSE -> "❌";
            case CANT_TELL -> "⚪";
        };
    }

    /**
     * Puts text from outside into a code span, where Markdown and GitHub treat it as plain text: no
     * emphasis, links, images or HTML, and no mentions, issue links or autolinks either. Backslash
     * escapes weren't enough for those: GitHub still linked "@name", "#1" and email addresses.
     *
     * <p>The fence is one backtick longer than the longest run inside, with a space inside it when
     * the text starts or ends with a backtick. Line breaks and other control characters become
     * spaces, since a code span can't hold them.
     */
    static String code(String text) {
        return span(text, false);
    }

    /**
     * {@link #code} for a table cell. A cell ends at a pipe, even inside a code span, unless the pipe
     * has a backslash; the cell then takes the backslash away again, so the reader sees a plain pipe.
     */
    static String cell(String text) {
        return span(text, true);
    }

    private static String span(String text, boolean inTable) {
        StringBuilder content = new StringBuilder(text.length() + 8);
        int longestRun = 0;
        int run = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            run = c == '`' ? run + 1 : 0;
            longestRun = Math.max(longestRun, run);
            if (c < 0x20 || c == 0x7F) {
                content.append(' ');
            } else if (c == '|' && inTable) {
                content.append("\\|");
            } else {
                content.append(c);
            }
        }
        if (content.length() == 0) {
            return "";
        }
        String fence = "`".repeat(longestRun + 1);
        boolean pad = content.charAt(0) == '`' || content.charAt(content.length() - 1) == '`';
        String space = pad ? " " : "";
        return fence + space + content + space + fence;
    }

    // Reasons from AssertJ or JUnit can be whole diffs, and a pull request comment has a size limit.
    private static String cap(String reason) {
        if (reason.length() <= REASON_LIMIT) {
            return reason;
        }
        int end = Character.isHighSurrogate(reason.charAt(REASON_LIMIT - 1)) ? REASON_LIMIT - 1 : REASON_LIMIT;
        return reason.substring(0, end) + "…";
    }
}
