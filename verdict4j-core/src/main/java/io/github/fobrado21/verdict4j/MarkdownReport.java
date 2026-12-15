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
 * model answered, which nobody controls. All of it is escaped, so it shows up as plain text: never
 * as an image, a link, HTML or a broken table.
 */
public final class MarkdownReport {

    private static final int WORSE_CASES_LISTED = 20;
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
            md.append("| ").append(escape(title))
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
        md.append("\n## ").append(escape(title)).append("\n\n")
                .append(marker(comparison.verdict())).append(" **").append(ExperimentResult.words(comparison.verdict()))
                .append("**: ").append(ExperimentResult.percent(comparison.baselineMean())).append(" → ")
                .append(ExperimentResult.percent(comparison.candidateMean())).append(" of runs passed (")
                .append(ExperimentResult.points(comparison.difference())).append(" points, ").append(level(comparison))
                .append(" interval ").append(interval(comparison.interval())).append("), on ")
                .append(result.cases().size()).append(" cases with ").append(runs).append(runs == 1 ? " run" : " runs")
                .append(" each.\n");

        if (result.everyRunFailed() && !result.cases().isEmpty()) {
            CaseResult first = result.cases().get(0);
            md.append("\n> **Warning:** ").append(ExperimentResult.BROKEN_TEST)
                    .append(" First failure (").append(escape(first.testCase().id())).append("): ")
                    .append(escape(ExperimentResult.firstReason(first.baselineFailures()))).append('\n');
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

    private static void row(StringBuilder md, CaseResult c, int runs) {
        md.append("| ").append(escape(c.testCase().id()))
                .append(" | ").append(c.baselinePassed()).append('/').append(runs)
                .append(" | ").append(c.candidatePassed()).append('/').append(runs)
                .append(" | ").append(c.candidateFailures().isEmpty() ? "" : escape(c.candidateFailures().get(0)))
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
     * Makes text from outside safe to embed: every ASCII punctuation mark gets a backslash, which
     * Markdown always reads as "this character, literally". That stops emphasis, links, images,
     * HTML, entities, autolinks (http\: and www\.) and table pipes. Line breaks and other control
     * characters become spaces, so a table row stays on one line.
     */
    static String escape(String text) {
        StringBuilder out = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                out.append(' ');
            } else if (isAsciiPunctuation(c)) {
                out.append('\\').append(c);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static boolean isAsciiPunctuation(char c) {
        return (c >= '!' && c <= '/') || (c >= ':' && c <= '@') || (c >= '[' && c <= '`') || (c >= '{' && c <= '~');
    }
}
