package io.github.fobrado21.verdict4j;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.DoubleFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What an {@link Experiment} found: the comparison of pass rates, how each case did, and, for calls
 * through {@link PromptUnderTest#run}, the latency, tokens and cost per answer. Made by
 * {@link Experiment}; a class rather than a record, so later versions can add to it without
 * breaking anyone.
 */
public final class ExperimentResult {

    private static final int WORST_CASES_SHOWN = 3;
    // Faster than this, an "answer" is in-process code, not a model call, and its timing is noise.
    private static final double SLOWEST_LATENCY_NOT_SHOWN = 0.001;

    private final int runs;
    private final int concurrency;
    private final boolean scored;
    private final Comparison comparison;
    private final List<CaseResult> cases;
    private final Measures measures;

    ExperimentResult(int runs, int concurrency, boolean scored, Comparison comparison, List<CaseResult> cases,
            Measures measures) {
        this.runs = runs;
        this.concurrency = concurrency;
        this.scored = scored;
        this.comparison = Objects.requireNonNull(comparison, "comparison");
        this.cases = List.copyOf(cases);
        this.measures = Objects.requireNonNull(measures, "measures");
    }

    /** How many times each case ran on each version. */
    public int runs() {
        return runs;
    }

    /**
     * True when each run was scored with a number ({@link Experiment#compareScores}), false when it
     * passed or failed. It says whether {@link #comparison()} holds average scores or pass rates.
     */
    public boolean scored() {
        return scored;
    }

    /** The pass rates or average scores on both sides, the interval for the change, and the verdict. */
    public Comparison comparison() {
        return comparison;
    }

    /** How each case did, in the order of the case file. */
    public List<CaseResult> cases() {
        return cases;
    }

    /**
     * Seconds per answer spent in model calls through {@link PromptUnderTest#run}, on each side.
     * Empty unless every run on both sides made such a call on its own thread, and every answer was
     * asked in one session: answers a {@link ResponseCache#onDisk disk cache} kept from another day
     * don't compare with today's. With several runs at a time ({@link Experiment#withConcurrency})
     * it includes any wait at the server.
     */
    public Optional<Change> latencySeconds() {
        return Optional.ofNullable(measures.latencySeconds);
    }

    /** Request tokens per answer. Empty unless every run's calls all reported token counts. */
    public Optional<Change> inputTokens() {
        return Optional.ofNullable(measures.inputTokens);
    }

    /** Answer tokens per answer. Empty unless every run's calls all reported token counts. */
    public Optional<Change> outputTokens() {
        return Optional.ofNullable(measures.outputTokens);
    }

    /**
     * US dollars per answer. Empty unless every run's calls all had a cost, which takes a priced
     * model ({@link Model#withPrice}) that reports token counts.
     */
    public Optional<Change> costUsd() {
        return Optional.ofNullable(measures.costUsd);
    }

    /** True when no run passed on either side, which usually means the test itself is broken. */
    public boolean everyRunFailed() {
        return !scored && cases.stream().allMatch(c -> c.baselineMean() == 0 && c.candidateMean() == 0);
    }

    /**
     * A short plain-text summary, for a console or a log:
     *
     * <pre>
     * 40 cases, 5 runs each
     * baseline   92.0% of runs passed
     * candidate  97.0% of runs passed
     * change     +5.0 points, 95% interval +2.0 to +8.0
     * verdict    better
     * </pre>
     *
     * <p>When the verdict is "worse", the cases that lost the most runs follow, each with the reason
     * its first failed run gave. Then latency, tokens and cost per answer, as far as they were
     * measured, and what was spent. A note follows when no case varied between runs, since 1 run per
     * case would then have given the same result for fewer calls.
     */
    public String summary() {
        StringBuilder text = new StringBuilder();
        text.append(cases.size()).append(" cases, ").append(runs).append(runs == 1 ? " run each\n" : " runs each\n");
        line(text, "baseline", value(comparison.baselineMean()) + (scored ? " average score" : " of runs passed"));
        line(text, "candidate", value(comparison.candidateMean()) + (scored ? " average score" : " of runs passed"));
        ConfidenceInterval interval = comparison.interval();
        line(text, "change", delta(comparison.difference()) + (scored ? ", " : " points, ")
                + Math.round(interval.level() * 100) + "% interval "
                + delta(interval.lower()) + " to " + delta(interval.upper()));
        text.append(String.format(Locale.ROOT, "%-10s %s", "verdict", words(comparison.verdict())));

        // Only under "worse": at a high pass rate a case or two always loses a run, and under any
        // other verdict listing them would be noise.
        List<CaseResult> worse = comparison.verdict() == Verdict.WORSE ? casesThatGotWorse() : List.of();
        for (int i = 0; i < Math.min(worse.size(), WORST_CASES_SHOWN); i++) {
            CaseResult c = worse.get(i);
            String label = i == 0 ? "got worse" : "";
            if (scored) {
                text.append('\n').append(String.format(Locale.ROOT, "%-10s %s: %s -> %s average score",
                        label, c.testCase().id(), value(c.baselineMean()), value(c.candidateMean())));
            } else {
                text.append('\n').append(String.format(Locale.ROOT, "%-10s %s: %d/%d -> %d/%d runs passed (%s)",
                        label, c.testCase().id(), c.baselinePassed(), runs, c.candidatePassed(), runs,
                        firstReason(c.candidateFailures())));
            }
        }
        if (worse.size() > WORST_CASES_SHOWN) {
            text.append('\n').append(String.format(Locale.ROOT, "%-10s and %d more", "", worse.size() - WORST_CASES_SHOWN));
        }
        for (MeasureRow row : measureRows()) {
            text.append('\n').append(String.format(Locale.ROOT, "%-10s %s -> %s per answer, %s",
                    row.name(), row.baseline(), row.candidate(), row.change()));
        }
        spent().ifPresent(spent -> text.append('\n').append(String.format(Locale.ROOT, "%-10s %s", "spent", spent)));
        String cache = Stream.concat(fromCache().stream(), unsaved().map(unsaved -> unsaved[0] + ": " + unsaved[1]).stream())
                .collect(Collectors.joining("; "));
        if (!cache.isEmpty()) {
            text.append('\n').append(String.format(Locale.ROOT, "%-10s %s", "cache", cache));
        }
        judge().ifPresent(judge -> text.append('\n').append(String.format(Locale.ROOT, "%-10s %s", "judge", judge)));
        for (String[] missing : notMeasured()) {
            text.append('\n').append(String.format(Locale.ROOT, "%-10s not measured: %s", missing[0], missing[1]));
        }
        if (latencyIncludesWaiting()) {
            text.append('\n').append(String.format(Locale.ROOT, "%-10s %s", "note", waitingNote()));
        }
        if (everyRunFailed() && !cases.isEmpty()) {
            CaseResult first = cases.get(0);
            text.append('\n').append(String.format(Locale.ROOT, "%-10s %s", "warning",
                    BROKEN_TEST + " First failure (" + first.testCase().id() + "): "
                            + firstReason(first.baselineFailures())));
        } else if (everyRunScoredTheSame()) {
            text.append('\n').append(String.format(Locale.ROOT, "%-10s %s", "warning", sameScoreWarning()));
        } else if (runsAddedNothing()) {
            text.append('\n').append(String.format(Locale.ROOT, "%-10s %s", "note", runsAddedNothingNote()));
        }
        return text.toString();
    }

    static final String BROKEN_TEST = "every run failed on both sides, so the test itself is probably broken.";

    /** Cases whose candidate passed fewer runs than its baseline, the biggest drop first. */
    List<CaseResult> casesThatGotWorse() {
        return cases.stream()
                .filter(c -> c.candidateMean() < c.baselineMean())
                .sorted(Comparator.comparingDouble((CaseResult c) -> c.candidateMean() - c.baselineMean()))
                .toList();
    }

    /** Cases whose candidate passed more runs than its baseline, the biggest gain first. */
    List<CaseResult> casesThatGotBetter() {
        return cases.stream()
                .filter(c -> c.candidateMean() > c.baselineMean())
                .sorted(Comparator.comparingDouble((CaseResult c) -> c.baselineMean() - c.candidateMean()))
                .toList();
    }

    // Every run on both sides got one and the same score: usually a scorer that isn't scoring, such
    // as a judge whose replies all come out as one number.
    boolean everyRunScoredTheSame() {
        return scored && !cases.isEmpty() && cases.stream().noneMatch(CaseResult::varied)
                && cases.stream().allMatch(c -> c.baselineMean() == cases.get(0).baselineMean()
                        && c.candidateMean() == cases.get(0).baselineMean());
    }

    String sameScoreWarning() {
        return "every run on both sides scored " + value(cases.get(0).baselineMean())
                + ", so the scorer probably isn't telling answers apart";
    }

    // No case varied between runs, so 1 run per case gives exactly these per-case scores, so exactly
    // this verdict. Not worth saying with 1 run, or when every run failed (the warning covers that).
    boolean runsAddedNothing() {
        return runs > 1 && !everyRunFailed() && !everyRunScoredTheSame() && noCaseVaried();
    }

    String runsAddedNothingNote() {
        return "every case gave the same " + (scored ? "score" : "result") + " on all " + runs
                + " runs, on both sides: 1 run per case would have given this result with " + runs + " times fewer calls";
    }

    /** A side's average as this kind of comparison shows it: "92.0%" or "3.50". */
    String value(double mean) {
        return value(scored, mean);
    }

    /** A change as this kind of comparison shows it: "+5.0" points or "+0.50". */
    String delta(double change) {
        return delta(scored, change);
    }

    static String value(boolean scored, double mean) {
        return scored ? String.format(Locale.ROOT, "%.2f", mean + 0.0) : percent(mean);
    }

    static String delta(boolean scored, double change) {
        return scored ? String.format(Locale.ROOT, "%+.2f", change + 0.0) : points(change);
    }

    /** One measure, ready to print: its name, both sides per answer, and the change. */
    record MeasureRow(String name, String baseline, String candidate, String change) {}

    /** Latency (when it's more than in-process noise), tokens and cost, as far as they were measured. */
    List<MeasureRow> measureRows() {
        List<MeasureRow> rows = new ArrayList<>();
        if (latencyShown()) {
            rows.add(row("latency", measures.latencySeconds, ExperimentResult::seconds));
        }
        if (measures.inputTokens != null) {
            rows.add(row("tokens in", measures.inputTokens, ExperimentResult::tokens));
            rows.add(row("tokens out", measures.outputTokens, ExperimentResult::tokens));
        }
        if (measures.costUsd != null) {
            rows.add(row("cost", measures.costUsd, ExperimentResult::usd));
        }
        return rows;
    }

    /**
     * What this comparison paid for its new answers, both sides together: "$0.0029 on 200 answers".
     * Answers from a {@link ResponseCache} were paid for before, so they don't count here.
     */
    Optional<String> spent() {
        if (measures.costUsd == null || measures.newAnswers == 0) {
            return Optional.empty();
        }
        return Optional.of(usd(measures.newCostUsd) + " on " + measures.newAnswers + " answers");
    }

    /**
     * What a {@link Judge} did: how often it gave an answer scored twice the same score, and its
     * calls, with their cost when every call had one.
     */
    Optional<String> judge() {
        if (measures.judgeCalls == 0) {
            return Optional.empty();
        }
        String calls = measures.judgeCalls + " calls" + (measures.judgeCostKnown ? ", " + usd(measures.judgeCostUsd) : "");
        if (measures.scoredTwice == 0) {
            return Optional.of(calls);
        }
        return Optional.of("gave the same score twice on " + measures.sameScoreTwice + " of " + measures.scoredTwice
                + " answers (" + Math.round(100.0 * measures.sameScoreTwice / measures.scoredTwice) + "%); " + calls);
    }

    /**
     * How many answers a {@link ResponseCache} gave: "80 of 160 answers came from the cache", with the
     * day the oldest was asked, in this machine's time zone, when some came from an earlier session,
     * so an old answer can't pass for a new one.
     */
    Optional<String> fromCache() {
        int cached = measures.cachedAnswers;
        if (cached == 0) {
            return Optional.empty();
        }
        String text = (cached == measures.runs ? "all " + cached : cached + " of " + measures.runs)
                + " answers came from the cache";
        if (measures.earliestReplayedMillis != Long.MAX_VALUE) {
            text += ", the oldest from "
                    + Instant.ofEpochMilli(measures.earliestReplayedMillis).atZone(ZoneId.systemDefault()).toLocalDate();
        }
        return Optional.of(text);
    }

    /**
     * New answers a cache on disk didn't save, and the first reason: {"3 new answers weren't saved",
     * reason}. The reason quotes a model or an exception, so the report puts it in a code span.
     */
    Optional<String[]> unsaved() {
        int unsaved = measures.unsavedAnswers;
        if (unsaved == 0) {
            return Optional.empty();
        }
        return Optional.of(new String[] {unsaved + (unsaved == 1 ? " new answer wasn't" : " new answers weren't")
                + " saved", measures.unsavedReason});
    }

    /**
     * Measures some runs reported and others didn't, each with the reason: {name, reason}. A measure
     * no run reported isn't listed, since a pipeline whose calls verdict4j doesn't see has nothing to
     * say, unless a run made a call verdict4j saw but couldn't measure: an adapter was there, and
     * silence would hide why every figure is missing.
     */
    List<String[]> notMeasured() {
        List<String[]> missing = new ArrayList<>();
        int all = measures.runs;
        boolean unseen = measures.runsWithUnseenCalls > 0;
        if (measures.untimedRuns > 0 && (measures.anyTimed() || unseen)) {
            missing.add(new String[] {"latency",
                    measures.untimedRuns + " of " + all + " runs made no call verdict4j could time"});
        } else if (measures.sessionsDiffer && measures.slowerSideSeconds >= SLOWEST_LATENCY_NOT_SHOWN) {
            missing.add(new String[] {"latency", measures.replayedRuns + " of " + all
                    + " runs replayed answers from an earlier session, and times from different sessions can't be compared"});
        }
        if (measures.runsWithoutTokens > 0 && (measures.anyTokens() || unseen)) {
            missing.add(new String[] {"tokens", measures.runsWithoutTokens + " of " + all + " runs came without token counts"});
        }
        if (measures.runsWithoutCost > 0 && measures.anyCost()) {
            missing.add(new String[] {"cost", measures.runsWithoutCost + " of " + all + " runs came without a cost"});
        }
        return missing;
    }

    boolean latencyIncludesWaiting() {
        return concurrency > 1 && latencyShown();
    }

    String waitingNote() {
        return "runs went " + concurrency + " at a time, so latency includes any wait at the server";
    }

    @Override
    public String toString() {
        return "ExperimentResult[" + cases.size() + " cases, " + runs + " runs, " + comparison.verdict() + "]";
    }

    private boolean latencyShown() {
        Change latency = measures.latencySeconds;
        return latency != null && Math.max(latency.baseline(), latency.candidate()) >= SLOWEST_LATENCY_NOT_SHOWN;
    }

    // The change as a share of the baseline, which reads the same for seconds, tokens and dollars.
    // The interval is left out when its ends print alike: every case moved by the same amount.
    private MeasureRow row(String name, Change change, DoubleFunction<String> format) {
        ConfidenceInterval interval = change.interval();
        String[] texts;
        if (change.baseline() > 0) {
            texts = relative(change.difference() / change.baseline(),
                    interval.lower() / change.baseline(), interval.upper() / change.baseline());
        } else {
            texts = new String[] {signed(change.difference(), format), signed(interval.lower(), format),
                signed(interval.upper(), format)};
        }
        String text = texts[1].equals(texts[2]) ? texts[0]
                : texts[0] + ", " + Math.round(interval.level() * 100) + "% interval " + texts[1] + " to " + texts[2];
        return new MeasureRow(name, format.apply(change.baseline()), format.apply(change.candidate()), text);
    }

    // One precision for the whole line: whole percents once any of them reaches 10%.
    private static String[] relative(double... shares) {
        boolean whole = false;
        for (double share : shares) {
            whole |= Math.abs(share * 100) >= 9.95;
        }
        String[] texts = new String[shares.length];
        for (int i = 0; i < shares.length; i++) {
            texts[i] = String.format(Locale.ROOT, whole ? "%+.0f%%" : "%+.1f%%", shares[i] * 100 + 0.0);
        }
        return texts;
    }

    private static String signed(double value, DoubleFunction<String> format) {
        return (value < 0 ? "-" : "+") + format.apply(Math.abs(value));
    }

    static String seconds(double seconds) {
        if (seconds >= 1) {
            return String.format(Locale.ROOT, "%.2f s", seconds);
        }
        double millis = seconds * 1000;
        return String.format(Locale.ROOT, millis >= 10 ? "%.0f ms" : millis >= 1 ? "%.1f ms" : "%.2f ms", millis);
    }

    static String tokens(double tokens) {
        return String.format(Locale.ROOT, tokens >= 10 ? "%.0f" : "%.1f", tokens);
    }

    // Two significant digits below a dollar, where answers usually cost fractions of a cent.
    static String usd(double dollars) {
        if (dollars == 0) {
            return "$0";
        }
        if (dollars >= 1) {
            return String.format(Locale.ROOT, "$%.2f", dollars);
        }
        return "$" + new BigDecimal(dollars).round(new MathContext(2)).toPlainString();
    }

    private boolean noCaseVaried() {
        return cases.stream().noneMatch(CaseResult::varied);
    }

    static String firstReason(List<String> failures) {
        return failures.isEmpty() ? "no reason given" : failures.get(0);
    }

    private static void line(StringBuilder text, String label, String value) {
        text.append(String.format(Locale.ROOT, "%-10s %s", label, value)).append('\n');
    }

    static String percent(double share) {
        return String.format(Locale.ROOT, "%.1f%%", share * 100 + 0.0);
    }

    // Adding 0.0 turns -0.0 into 0.0, so nothing prints as "-0.0".
    static String points(double share) {
        return String.format(Locale.ROOT, "%+.1f", share * 100 + 0.0);
    }

    static String words(Verdict verdict) {
        return switch (verdict) {
            case BETTER -> "better";
            case WORSE -> "worse";
            case CANT_TELL -> "can't tell yet";
        };
    }
}
