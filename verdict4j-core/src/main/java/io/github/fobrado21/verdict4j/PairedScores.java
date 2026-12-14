package io.github.fobrado21.verdict4j;

import java.util.List;

/**
 * Each case's average score on both sides; index {@code i} is the same case everywhere. The
 * failure lists hold, per case, why each failed run failed (empty for numeric scores).
 */
record PairedScores(
        double[] baseline,
        double[] candidate,
        List<List<String>> baselineFailures,
        List<List<String>> candidateFailures) {}
