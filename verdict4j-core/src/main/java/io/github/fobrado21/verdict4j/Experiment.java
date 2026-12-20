package io.github.fobrado21.verdict4j;

import java.time.Duration;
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
    private final ResponseCache cache;
    private final Duration runTimeout;

    private Experiment(List<Case> cases, int runs, int concurrency, PairedBootstrap bootstrap, ResponseCache cache,
            Duration runTimeout) {
        this.cases = cases;
        this.runs = runs;
        this.concurrency = concurrency;
        this.bootstrap = bootstrap;
        this.cache = cache;
        this.runTimeout = runTimeout;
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
        return new Experiment(copy, DEFAULT_RUNS, 1, new PairedBootstrap(), null, null);
    }

    /** How many times each case runs on each version. The default is 5. */
    public Experiment withRuns(int runs) {
        if (runs < 1) {
            throw new IllegalArgumentException("runs must be at least 1, got " + runs);
        }
        return new Experiment(cases, runs, concurrency, bootstrap, cache, runTimeout);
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
        return new Experiment(cases, runs, concurrency, bootstrap, cache, runTimeout);
    }

    /** The statistics settings: resamples, confidence level and seed. */
    public Experiment withBootstrap(PairedBootstrap bootstrap) {
        return new Experiment(cases, runs, concurrency, Objects.requireNonNull(bootstrap, "bootstrap"), cache, runTimeout);
    }

    /**
     * Keeps the model's answers in {@code cache} and takes them from there when this or another
     * comparison asked the same before: a second metric over the same versions then pays for nothing.
     * Each side, case, run and call keeps its own answer, so nothing is shared that shouldn't be. Off
     * by default; see {@link ResponseCache}.
     */
    public Experiment withCache(ResponseCache cache) {
        return new Experiment(cases, runs, concurrency, bootstrap, Objects.requireNonNull(cache, "cache"), runTimeout);
    }

    /**
     * Stops the comparison with a {@link RunFailedException} that names the run when one takes longer
     * than {@code limit}, instead of waiting on it: a call that never returns would otherwise hold
     * the comparison, and the build, until something else gives up. Off by default. Set it well
     * above a slow run, since it guards against hangs, not slowness: a run that took too long stops
     * the comparison, and never counts as failed, which would make the slower side look worse.
     *
     * <p>The run is interrupted. At concurrency 1 it is on the caller's thread, so the comparison
     * ends once the run gives way to the interrupt, as Java's {@code HttpClient} and most blocking
     * waits do; a call that ignores interrupts holds on until it returns, as the OpenAI SDK's client
     * does in a socket read, so give such a client its own timeout. Above 1 the comparison
     * ends at once, after waiting up to 10 seconds for the runs it interrupted, and a run that
     * ignores the interrupt is left to finish on its own daemon thread.
     *
     * @throws IllegalArgumentException if {@code limit} is under a millisecond
     */
    public Experiment withRunTimeout(Duration limit) {
        Objects.requireNonNull(limit, "limit");
        if (limit.compareTo(Duration.ofMillis(1)) < 0) {
            throw new IllegalArgumentException("the run timeout must be at least 1 ms, got " + limit);
        }
        return new Experiment(cases, runs, concurrency, bootstrap, cache, limit);
    }

    /**
     * Runs the comparison: each run passes or fails, and the pass rates are compared.
     *
     * @throws RunFailedException if a run couldn't happen; nothing is compared then
     */
    public <V> ExperimentResult compare(V baseline, V candidate, CaseRun<? super V> run) {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(run, "run");
        PairedScores scores = repeatedRuns()
                .passFail(cases, c -> run.run(c, baseline), c -> run.run(c, candidate));
        return result(scores, false);
    }

    /**
     * Runs the comparison with a number for each run instead of a pass or a fail, a 1-5 judge score
     * say, and compares the average scores. Higher is better; negate a measure where lower is better.
     * A separate name from {@link #compare}, so a lambda can't fit both.
     *
     * @throws RunFailedException if a run couldn't happen, failed a check, or scored something that
     *     isn't a finite number; nothing is compared then
     */
    public <V> ExperimentResult compareScores(V baseline, V candidate, CaseScore<? super V> score) {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(candidate, "candidate");
        Objects.requireNonNull(score, "score");
        PairedScores scores = repeatedRuns()
                .score(cases, c -> score.score(c, baseline), c -> score.score(c, candidate));
        return result(scores, true);
    }

    private RepeatedRuns repeatedRuns() {
        return new RepeatedRuns(runs, bootstrap, concurrency, cache, runTimeout, RepeatedRuns.STOP_WAIT);
    }

    private ExperimentResult result(PairedScores scores, boolean scored) {
        Comparison comparison = bootstrap.compare(scores.baseline(), scores.candidate());
        List<CaseResult> results = new ArrayList<>();
        for (int i = 0; i < cases.size(); i++) {
            boolean varied = scores.baselineSpread()[i] > 0 || scores.candidateSpread()[i] > 0;
            results.add(new CaseResult(cases.get(i), scored, runs, scores.baseline()[i], scores.candidate()[i], varied,
                    scores.baselineFailures().get(i), scores.candidateFailures().get(i)));
        }
        return new ExperimentResult(runs, concurrency, scored, comparison, results, Measures.of(scores, bootstrap));
    }
}
