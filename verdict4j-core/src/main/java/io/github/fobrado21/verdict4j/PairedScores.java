package io.github.fobrado21.verdict4j;

import io.github.fobrado21.verdict4j.RunMeter.RunUsage;
import java.util.List;

/**
 * Each case's average score on both sides; index {@code i} is the same case everywhere. The
 * failure lists hold, per case, why each failed run failed (empty for numeric scores). The spreads
 * are each case's highest run score minus its lowest. The usage arrays hold, per case and run, what
 * that run's model calls added up to.
 */
record PairedScores(
        double[] baseline,
        double[] candidate,
        List<List<String>> baselineFailures,
        List<List<String>> candidateFailures,
        double[] baselineSpread,
        double[] candidateSpread,
        RunUsage[][] baselineUsage,
        RunUsage[][] candidateUsage) {}
