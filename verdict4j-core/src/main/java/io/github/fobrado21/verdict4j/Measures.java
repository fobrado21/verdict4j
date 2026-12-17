package io.github.fobrado21.verdict4j;

import io.github.fobrado21.verdict4j.RunMeter.RunUsage;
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
    final int runsWithoutCost;
    final int cachedAnswers;
    final int newAnswers;
    final double newCostUsd;
    final int judgeCalls;
    final double judgeCostUsd;
    final boolean judgeCostKnown;
    final int scoredTwice;
    final int sameScoreTwice;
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
        latencySeconds = untimedRuns > 0 ? null
                : change(bootstrap, baseline, candidate, usage -> usage.nanos() / 1e9);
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
