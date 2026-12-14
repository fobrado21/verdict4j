package io.github.fobrado21.verdict4j;

/** Each case's average score on both sides; index {@code i} is the same case in both arrays. */
record PairedScores(double[] baseline, double[] candidate) {}
