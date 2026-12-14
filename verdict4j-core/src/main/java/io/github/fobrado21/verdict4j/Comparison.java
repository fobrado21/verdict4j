package io.github.fobrado21.verdict4j;

import java.util.Objects;

/**
 * The result of comparing a baseline with a candidate over the same cases.
 *
 * @param cases how many cases were compared
 * @param baselineMean the baseline's average score
 * @param candidateMean the candidate's average score
 * @param difference the average of candidate minus baseline, case by case
 * @param interval where the true difference likely is
 * @param verdict what the interval says about the change
 */
public record Comparison(
        int cases,
        double baselineMean,
        double candidateMean,
        double difference,
        ConfidenceInterval interval,
        Verdict verdict) {

    public Comparison {
        Objects.requireNonNull(interval, "interval");
        Objects.requireNonNull(verdict, "verdict");
    }
}
