package io.github.fobrado21.verdict4j;

import io.github.fobrado21.verdict4j.internal.Results;
import io.github.fobrado21.verdict4j.internal.Results.Entry;
import io.github.fobrado21.verdict4j.internal.Results.Outcome;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Turns comparisons into one Markdown document, for a file, a CI job summary or a pull request
 * comment. An overview table comes first, then a section per comparison with its numbers, any
 * note or warning, the cases that moved the way the verdict says (under "better" or "worse") and
 * every case in a collapsed table, with the first reason each side failed.
 *
 * <p>Titles, case ids and failure reasons come from outside, and failure reasons quote what the
 * model answered, which nobody controls. All of it goes into code spans, so it shows up as plain
 * text: never as an image, a link, HTML, a GitHub mention or issue link, or a broken table.
 */
public final class MarkdownReport {

    private static final int MOVED_CASES_LISTED = 20;
    private static final int REASON_LIMIT = 300;
    private static final String CASE_TABLE_HEADER = """
            | Case | Baseline | Candidate | Why the baseline failed (first time) | Why the candidate failed (first time) |
            |---|---:|---:|---|---|
            """;
    private static final String SCORED_CASE_TABLE_HEADER = """
            | Case | Baseline | Candidate |
            |---|---:|---:|
            """;

    private MarkdownReport() {}

    /**
     * Renders the comparisons, in the map's order.
     *
     * @param results each comparison by its title, usually {@code TestClass.method}
     */
    public static String render(Map<String, ExperimentResult> results) {
        Objects.requireNonNull(results, "results");
        List<Map.Entry<String, Entry>> titled = new ArrayList<>();
        results.forEach((title, result) -> titled.add(Map.entry(title,
                new Entry(title, title, "", Outcome.COMPARED, null, null, result.scored(), result.runs(),
                        result.comparison(), section(result)))));
        return compose(titled, true);
    }

    /** Entries from results files, possibly of several JVMs, sorted by title. */
    static String renderEntries(Collection<Entry> entries) {
        return compose(sorted(entries), true);
    }

    /**
     * The overview of {@link #renderEntries}, without its title or a section per comparison, and
     * with the git baselines named instead: short enough for a pull request comment.
     */
    static String renderSummary(Collection<Entry> entries) {
        return compose(sorted(entries), false);
    }

    /**
     * In place of a report whose results couldn't be used, with or without the title: what went
     * wrong, quoted, since it holds paths and parser messages.
     */
    static String renderProblem(String problem, boolean full) {
        return (full ? "# verdict4j report\n\n" : "") + "> **Warning:** no verdicts here, because verdict4j couldn't use "
                + "the results its tests left: " + code(problem) + "\n";
    }

    private static List<Map.Entry<String, Entry>> sorted(Collection<Entry> entries) {
        List<Map.Entry<String, Entry>> titled = new ArrayList<>(Results.titles(entries).entrySet().stream()
                .map(e -> Map.entry(e.getValue(), e.getKey())).toList());
        titled.sort(Map.Entry.comparingByKey());
        return titled;
    }

    // The overview table, then what stopped or was skipped, then a section per comparison. Entries
    // read back from results files had their sections rendered in the JVM that ran them.
    private static String compose(List<Map.Entry<String, Entry>> titled, boolean full) {
        StringBuilder md = new StringBuilder(full ? "# verdict4j report\n\n" : "");
        List<Map.Entry<String, Entry>> compared = titled.stream()
                .filter(e -> e.getValue().outcome() == Outcome.COMPARED).toList();
        if (compared.isEmpty()) {
            md.append("No comparisons ran.\n");
        } else {
            md.append("| Comparison | Baseline | Candidate | Change | Interval | Verdict |\n");
            md.append("|---|---:|---:|---:|---|---|\n");
            for (Map.Entry<String, Entry> e : compared) {
                Comparison comparison = e.getValue().comparison();
                boolean scored = e.getValue().scored();
                md.append("| ").append(cell(e.getKey()))
                        .append(" | ").append(ExperimentResult.value(scored, comparison.baselineMean()))
                        .append(" | ").append(ExperimentResult.value(scored, comparison.candidateMean()))
                        .append(" | ").append(ExperimentResult.delta(scored, comparison.difference()))
                        .append(" | ").append(interval(scored, comparison)).append(" (").append(level(comparison)).append(")")
                        .append(" | ").append(marker(comparison.verdict())).append(' ')
                        .append(ExperimentResult.words(comparison.verdict()))
                        .append(" |\n");
            }
            md.append('\n').append(legend(compared.stream().map(e -> e.getValue().scored()).toList()))
                    .append("A verdict needs the whole interval on one side of zero.\n");
        }
        // A section names its comparison's git baseline; without sections, say it once here.
        List<String> fromGit = titled.stream().map(e -> e.getValue().baseline()).filter(Objects::nonNull).distinct()
                .map(MarkdownReport::code).toList();
        if (!full && !fromGit.isEmpty()) {
            md.append("\nBaselines from git: ").append(String.join(", ", fromGit)).append(".\n");
        }
        reasons(md, titled, Outcome.STOPPED, "Stopped before a verdict");
        reasons(md, titled, Outcome.SKIPPED, "Skipped");
        if (!full) {
            return md.toString();
        }
        for (Map.Entry<String, Entry> e : compared) {
            md.append("\n## ").append(code(e.getKey())).append("\n\n");
            if (e.getValue().baseline() != null) {
                md.append("Baseline: the candidate with its files at ").append(code(e.getValue().baseline())).append(".\n\n");
            }
            md.append(e.getValue().section());
        }
        return md.toString();
    }

    private static void reasons(StringBuilder md, List<Map.Entry<String, Entry>> titled, Outcome outcome, String heading) {
        List<Map.Entry<String, Entry>> listed = titled.stream().filter(e -> e.getValue().outcome() == outcome).toList();
        if (listed.isEmpty()) {
            return;
        }
        md.append('\n').append(heading).append(":\n\n| Comparison | Why |\n|---|---|\n");
        for (Map.Entry<String, Entry> e : listed) {
            md.append("| ").append(cell(e.getKey())).append(" | ").append(cell(cap(e.getValue().reason()))).append(" |\n");
        }
    }

    /** A comparison's section, without its heading: rendered where it ran, kept in its results file. */
    static String section(ExperimentResult result) {
        StringBuilder md = new StringBuilder();
        Comparison comparison = result.comparison();
        int runs = result.runs();
        md.append(marker(comparison.verdict())).append(" **").append(ExperimentResult.words(comparison.verdict()))
                .append("**: ").append(result.value(comparison.baselineMean())).append(" → ")
                .append(result.value(comparison.candidateMean()))
                .append(result.scored() ? " average score (" : " of runs passed (")
                .append(result.delta(comparison.difference())).append(result.scored() ? ", " : " points, ")
                .append(level(comparison)).append(" interval ").append(interval(result.scored(), comparison)).append("), on ")
                .append(result.cases().size()).append(" cases with ").append(runs).append(runs == 1 ? " run" : " runs")
                .append(" each.\n");
        measures(md, result);

        if (result.everyRunFailed() && !result.cases().isEmpty()) {
            CaseResult first = result.cases().get(0);
            md.append("\n> **Warning:** ").append(ExperimentResult.BROKEN_TEST)
                    .append(" First failure (").append(code(first.testCase().id())).append("): ")
                    .append(code(cap(ExperimentResult.firstReason(first.baselineFailures())))).append('\n');
        } else if (result.everyRunScoredTheSame()) {
            md.append("\n> **Warning:** ").append(result.sameScoreWarning()).append(".\n");
        } else if (result.runsAddedNothing()) {
            md.append("\n> **Note:** ").append(result.runsAddedNothingNote()).append('\n');
        }

        // Only the way the verdict points: at a high pass rate a case or two always loses a run, so
        // under "can't tell" either list would be noise. Under "better" it's what the change fixed,
        // with why the baseline failed. Every case is still in the collapsed table below.
        List<CaseResult> moved = switch (comparison.verdict()) {
            case WORSE -> result.casesThatGotWorse();
            case BETTER -> result.casesThatGotBetter();
            case CANT_TELL -> List.of();
        };
        if (!moved.isEmpty()) {
            md.append(comparison.verdict() == Verdict.WORSE ? "\nCases that got worse" : "\nCases that got better")
                    .append(", most first:\n\n").append(caseTableHeader(result));
            moved.stream().limit(MOVED_CASES_LISTED).forEach(c -> row(md, result, c));
            if (moved.size() > MOVED_CASES_LISTED) {
                md.append("\nAnd ").append(moved.size() - MOVED_CASES_LISTED).append(" more.\n");
            }
        }

        md.append("\n<details>\n<summary>All ").append(result.cases().size()).append(" cases</summary>\n\n")
                .append(caseTableHeader(result));
        result.cases().forEach(c -> row(md, result, c));
        md.append("\n</details>\n");
        return md.toString();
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
        result.unsaved().ifPresent(unsaved -> md.append("\n> **Not saved:** ").append(unsaved[0]).append(": ")
                .append(code(unsaved[1])).append("\n"));
        result.judge().ifPresent(judge -> md.append("\nJudge: ").append(dollars(judge)).append(".\n"));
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

    // Says what the numbers in the overview are, for the kinds of comparison it holds.
    private static String legend(List<Boolean> scored) {
        boolean passRates = scored.contains(false);
        boolean scores = scored.contains(true);
        if (passRates && scores) {
            return "Pass rates are the share of runs that passed, and their changes are in percentage points. "
                    + "Scores are averages per run, and their changes are in the score's own units. ";
        }
        return scores ? "Scores are averages per run, and changes are in the score's own units. "
                : "Pass rates are the share of runs that passed, and changes are in percentage points. ";
    }

    private static String caseTableHeader(ExperimentResult result) {
        return result.scored() ? SCORED_CASE_TABLE_HEADER : CASE_TABLE_HEADER;
    }

    // Scored runs have no pass counts and no failure reasons: just each side's average.
    private static void row(StringBuilder md, ExperimentResult result, CaseResult c) {
        md.append("| ").append(cell(c.testCase().id()));
        if (result.scored()) {
            md.append(" | ").append(result.value(c.baselineMean()))
                    .append(" | ").append(result.value(c.candidateMean())).append(" |\n");
            return;
        }
        int runs = result.runs();
        md.append(" | ").append(c.baselinePassed()).append('/').append(runs)
                .append(" | ").append(c.candidatePassed()).append('/').append(runs)
                .append(" | ").append(firstReason(c.baselineFailures()))
                .append(" | ").append(firstReason(c.candidateFailures()))
                .append(" |\n");
    }

    private static String firstReason(List<String> failures) {
        return failures.isEmpty() ? "" : cell(cap(failures.get(0)));
    }

    private static String interval(boolean scored, Comparison comparison) {
        ConfidenceInterval interval = comparison.interval();
        return ExperimentResult.delta(scored, interval.lower()) + " to " + ExperimentResult.delta(scored, interval.upper());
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
