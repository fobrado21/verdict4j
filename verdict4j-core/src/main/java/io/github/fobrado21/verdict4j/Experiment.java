package io.github.fobrado21.verdict4j;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Runs every case several times on a baseline and a candidate, checks each answer, and compares
 * how often each version passed. This is verdict4j without any test framework; the JUnit
 * extension is a thin layer over it.
 *
 * <pre>
 * ExperimentResult result = Experiment.of(CaseFile.read(in, "support.jsonl"))
 *     .withRuns(5)
 *     .compare(before, after, (c, reply) -&gt;
 *         check(reply.run(c.input())).contains(c.expected("orderNumber")));
 * System.out.println(result.summary());
 * </pre>
 *
 * <p>A version can be anything: a {@link PromptUnderTest}, a model, or your own pipeline. Each case
 * runs on the baseline, then the candidate, then again, so drift during a session hits both alike.
 * Runs go one at a time unless {@link #withConcurrency} says otherwise. Instances are immutable.
 */
public final class Experiment {

    public static final int DEFAULT_RUNS = 5;

    private final List<Case> cases;
    private final int runs;
    private final int concurrency;
    private final PairedBootstrap bootstrap;

    private Experiment(List<Case> cases, int runs, int concurrency, PairedBootstrap bootstrap) {
        this.cases = cases;
        this.runs = runs;
        this.concurrency = concurrency;
        this.bootstrap = bootstrap;
    }

    /**
     * @throws IllegalArgumentException if there are too few cases to compare, or two share an id.
     *     Checked here, before any model is called.
     */
    public static Experiment of(List<Case> cases) {
        List<Case> copy = List.copyOf(Objects.requireNonNull(cases, "cases"));
        if (copy.size() < PairedBootstrap.MIN_CASES) {
            throw new IllegalArgumentException(
                    "need at least " + PairedBootstrap.MIN_CASES + " cases to compare, got " + copy.size());
        }
        Set<String> ids = new HashSet<>();
        for (Case c : copy) {
            if (!ids.add(c.id())) {
                throw new IllegalArgumentException("two cases have the id \"" + c.id() + "\"");
            }
        }
        return new Experiment(copy, DEFAULT_RUNS, 1, new PairedBootstrap());
    }

    /** How many times each case runs on each version. The default is 5. */
    public Experiment withRuns(int runs) {
        if (runs < 1) {
            throw new IllegalArgumentException("runs must be at least 1, got " + runs);
        }
        return new Experiment(cases, runs, concurrency, bootstrap);
    }

    /**
     * How many runs may be in flight at once. The default, 1, runs them one after another.
     *
     * <p>Above 1, the {@link CaseRun} is called from several of verdict4j's threads at the same time,
     * so it must not share mutable state between calls, and anything tied to the caller's thread (a
     * transaction, a security context, logging MDC) isn't there. The {@link Model}s already have to
     * be thread-safe.
     * The result is the same either way: each run's outcome is kept in its own place, whichever call
     * finishes first. Mind the provider's rate limits; its SDK retries the ones it hits.
     */
    public Experiment withConcurrency(int concurrency) {
        if (concurrency < 1) {
            throw new IllegalArgumentException("concurrency must be at least 1, got " + concurrency);
        }
        return new Experiment(cases, runs, concurrency, bootstrap);
    }

    /** The statistics settings: resamples, confidence level and seed. */
    public Experiment withBootstrap(PairedBootstrap bootstrap) {
        return new Experiment(cases, runs, concurrency, Objects.requireNonNull(bootstrap, "bootstrap"));
    }

    /**
     * Runs the comparison.
     *
     * @throws RunFailedException if a run couldn't happen; nothing is compared then
     */
    public <V> ExperimentResult compare(V baseline, V candidate, CaseRun<? super V> run) {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(run, "run");
        PairedScores scores = new RepeatedRuns(runs, bootstrap, concurrency)
                .passFail(cases, c -> run.run(c, baseline), c -> run.run(c, candidate));
        Comparison comparison = bootstrap.compare(scores.baseline(), scores.candidate());

        List<CaseResult> results = new ArrayList<>();
        for (int i = 0; i < cases.size(); i++) {
            List<String> baselineFailures = scores.baselineFailures().get(i);
            List<String> candidateFailures = scores.candidateFailures().get(i);
            results.add(new CaseResult(cases.get(i), runs - baselineFailures.size(), runs - candidateFailures.size(),
                    baselineFailures, candidateFailures));
        }
        return new ExperimentResult(runs, concurrency, comparison, results, Measures.of(scores, bootstrap));
    }
}
