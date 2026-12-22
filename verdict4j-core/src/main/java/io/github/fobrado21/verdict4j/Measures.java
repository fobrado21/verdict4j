package io.github.fobrado21.verdict4j;

import io.github.fobrado21.verdict4j.RunMeter.RunUsage;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;

/**
 * Latency, tokens and cost per answer across a comparison. A measure is compared only when every run
 * on both sides reported it: averaging over the runs that did would drop data from one side, the
 * same bias a dropped run would cause. Otherwise it's left out, and the count of runs without it
 * says why.
 */
final class Measures {

    final int runs;
    final int untimedRuns;
    final int runsWithoutTokens;
    /** Runs that made a call verdict4j couldn't see the figures of: they were measured, and came out unknown. */
    final int runsWithUnseenCalls;
    final int runsWithoutCost;
    final int cachedAnswers;
    final int newAnswers;
    final double newCostUsd;
    final int judgeCalls;
    final double judgeCostUsd;
    final boolean judgeCostKnown;
    final int scoredTwice;
    final int sameScoreTwice;
    /** Runs with an answer replayed from another session than this JVM's. */
    final int replayedRuns;
    /** The answers were asked in more than one session, so their times don't compare. */
    final boolean sessionsDiffer;
    /** When the oldest answer replayed from another session was asked, or {@code Long.MAX_VALUE}. */
    final long earliestReplayedMillis;
    final int unsavedAnswers;
    final String unsavedReason;
    /** The slower side's average time per answer, compared or not; 0 when some run made no call. */
    final double slowerSideSeconds;
    final Change latencySeconds;
    final Change inputTokens;
    final Change outputTokens;
    final Change costUsd;

    private Measures(PairedScores scores, PairedBootstrap bootstrap) {
        RunUsage[][] baseline = scores.baselineUsage();
        RunUsage[][] candidate = scores.candidateUsage();
        runs = count(baseline, usage -> true) + count(candidate, usage -> true);
        untimedRuns = count(baseline, usage -> !usage.timed()) + count(candidate, usage -> !usage.timed());
        runsWithoutTokens = count(baseline, usage -> !usage.tokensKnown()) + count(candidate, usage -> !usage.tokensKnown());
        runsWithUnseenCalls = count(baseline, RunUsage::unseenCall) + count(candidate, RunUsage::unseenCall);
        runsWithoutCost = count(baseline, usage -> !usage.costKnown()) + count(candidate, usage -> !usage.costKnown());
        cachedAnswers = count(baseline, RunUsage::fromCache) + count(candidate, RunUsage::fromCache);
        newAnswers = count(baseline, usage -> usage.timed() && !usage.fromCache())
                + count(candidate, usage -> usage.timed() && !usage.fromCache());
        newCostUsd = sum(baseline, RunUsage::newCostUsd) + sum(candidate, RunUsage::newCostUsd);
        judgeCalls = (int) (sum(baseline, RunUsage::judgeCalls) + sum(candidate, RunUsage::judgeCalls));
        judgeCostUsd = sum(baseline, RunUsage::judgeCostUsd) + sum(candidate, RunUsage::judgeCostUsd);
        judgeCostKnown = count(baseline, usage -> !usage.judgeCostKnown()) + count(candidate, usage -> !usage.judgeCostKnown()) == 0;
        scoredTwice = (int) (sum(baseline, RunUsage::scoredTwice) + sum(candidate, RunUsage::scoredTwice));
        sameScoreTwice = (int) (sum(baseline, RunUsage::sameScoreTwice) + sum(candidate, RunUsage::sameScoreTwice));
        Set<String> sessions = new HashSet<>();
        boolean mixed = false;
        int replayed = 0;
        long earliest = Long.MAX_VALUE;
        int unsaved = 0;
        String reason = null;
        for (RunUsage[][] side : List.of(baseline, candidate)) {
            for (RunUsage[] runs : side) {
                for (RunUsage run : runs) {
                    if (run.session() != null) {
                        sessions.add(run.session());
                    }
                    mixed |= run.mixedSessions();
                    replayed += run.earliestReplayedMillis() != Long.MAX_VALUE ? 1 : 0;
                    earliest = Math.min(earliest, run.earliestReplayedMillis());
                    unsaved += run.unsavedCalls();
                    reason = reason == null ? run.unsavedReason() : reason;
                }
            }
        }
        replayedRuns = replayed;
        sessionsDiffer = mixed || sessions.size() > 1;
        earliestReplayedMillis = earliest;
        unsavedAnswers = unsaved;
        unsavedReason = reason;
        Change latency = untimedRuns > 0 ? null : change(bootstrap, baseline, candidate, usage -> usage.nanos() / 1e9);
        slowerSideSeconds = latency == null ? 0 : Math.max(latency.baseline(), latency.candidate());
        // Times from different sessions would compare the server's load on two days, not the versions.
        latencySeconds = sessionsDiffer ? null : latency;
        inputTokens = runsWithoutTokens > 0 ? null
                : change(bootstrap, baseline, candidate, usage -> usage.inputTokens());
        outputTokens = runsWithoutTokens > 0 ? null
                : change(bootstrap, baseline, candidate, usage -> usage.outputTokens());
        costUsd = runsWithoutCost > 0 ? null : change(bootstrap, baseline, candidate, RunUsage::costUsd);
    }

    static Measures of(PairedScores scores, PairedBootstrap bootstrap) {
        return new Measures(scores, bootstrap);
    }

    /** False when no run made a call through {@link PromptUnderTest#run}: then there's nothing to say. */
    boolean anyTimed() {
        return untimedRuns < runs;
    }

    boolean anyTokens() {
        return runsWithoutTokens < runs;
    }

    boolean anyCost() {
        return runsWithoutCost < runs;
    }

    private static double sum(RunUsage[][] usage, ToDoubleFunction<RunUsage> value) {
        double sum = 0;
        for (RunUsage[] runs : usage) {
            for (RunUsage run : runs) {
                sum += value.applyAsDouble(run);
            }
        }
        return sum;
    }

    private static int count(RunUsage[][] usage, Predicate<RunUsage> which) {
        int count = 0;
        for (RunUsage[] runs : usage) {
            for (RunUsage run : runs) {
                if (which.test(run)) {
                    count++;
                }
            }
        }
        return count;
    }

    // Per-case averages, then the same paired bootstrap as the verdict. With the same runs per case,
    // the average of the per-case averages is the average per answer.
    private static Change change(PairedBootstrap bootstrap, RunUsage[][] baseline, RunUsage[][] candidate,
            ToDoubleFunction<RunUsage> value) {
        Comparison comparison = bootstrap.compare(perCase(baseline, value), perCase(candidate, value));
        return new Change(comparison.baselineMean(), comparison.candidateMean(), comparison.interval());
    }

    private static double[] perCase(RunUsage[][] usage, ToDoubleFunction<RunUsage> value) {
        double[] means = new double[usage.length];
        for (int i = 0; i < usage.length; i++) {
            double sum = 0;
            for (RunUsage run : usage[i]) {
                sum += value.applyAsDouble(run);
            }
            means[i] = sum / usage[i].length;
        }
        return means;
    }
}
