package io.github.fobrado21.verdict4j;

import io.github.fobrado21.verdict4j.RunMeter.RunUsage;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs every case several times on the baseline and on the candidate, averages each case's scores,
 * and compares the two sides. {@link Experiment} is the public way in.
 *
 * <p>Runs are queued alternating between the sides, so a provider that slows down or changes during
 * the session affects both alike. With a concurrency above 1 that many run at once, on daemon
 * threads; each run's outcome has its own slot, so the order calls finish in changes nothing. A run
 * that can't happen stops the whole comparison: nothing new starts, runs in flight are interrupted,
 * and the comparison waits up to 10 seconds for them to end before it reports the failure.
 */
final class RepeatedRuns {

    private static final AtomicInteger THREADS = new AtomicInteger();
    private static final long STOP_WAIT_SECONDS = 10;

    private final int runs;
    private final PairedBootstrap bootstrap;
    private final int concurrency;
    private final ResponseCache cache;

    RepeatedRuns(int runs) {
        this(runs, new PairedBootstrap(), 1);
    }

    RepeatedRuns(int runs, PairedBootstrap bootstrap) {
        this(runs, bootstrap, 1);
    }

    RepeatedRuns(int runs, PairedBootstrap bootstrap, int concurrency) {
        this(runs, bootstrap, concurrency, null);
    }

    /** @param cache where model answers are kept between comparisons, or null for none */
    RepeatedRuns(int runs, PairedBootstrap bootstrap, int concurrency, ResponseCache cache) {
        if (runs < 1) {
            throw new IllegalArgumentException("runs must be at least 1, got " + runs);
        }
        if (concurrency < 1) {
            throw new IllegalArgumentException("concurrency must be at least 1, got " + concurrency);
        }
        this.runs = runs;
        this.bootstrap = Objects.requireNonNull(bootstrap, "bootstrap");
        this.concurrency = concurrency;
        this.cache = cache;
    }

    <C> Comparison compare(List<C> cases, Scorer<C> baseline, Scorer<C> candidate) {
        PairedScores scores = score(cases, baseline, candidate);
        return bootstrap.compare(scores.baseline(), scores.candidate());
    }

    /** Numeric scores, for example from a judge. Any exception, AssertionError included, stops. */
    <C> PairedScores score(List<C> cases, Scorer<C> baseline, Scorer<C> candidate) {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(candidate, "candidate");
        return run(cases, numeric(baseline), numeric(candidate));
    }

    /**
     * Pass/fail runs: 1 if the body finishes, 0 at the first {@link AssertionError}, whose message
     * is kept. Any assertion library counts, and so does a Java {@code assert} inside code the body
     * calls when assertions are on (Surefire turns them on). Other exceptions stop the comparison.
     */
    <C> PairedScores passFail(List<C> cases, Scorer.Body<C> baseline, Scorer.Body<C> candidate) {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(candidate, "candidate");
        return run(cases, passFail(baseline), passFail(candidate));
    }

    private <C> PairedScores run(List<C> cases, Trial<C> baseline, Trial<C> candidate) {
        Objects.requireNonNull(cases, "cases");
        Outcome[][] baselineOutcomes = new Outcome[cases.size()][runs];
        Outcome[][] candidateOutcomes = new Outcome[cases.size()][runs];
        List<Runnable> plan = new ArrayList<>();
        for (int i = 0; i < cases.size(); i++) {
            C testCase = cases.get(i);
            int index = i;
            for (int run = 1; run <= runs; run++) {
                int slot = run - 1;
                plan.add(() -> baselineOutcomes[index][slot] = runOnce(baseline, "baseline", testCase, index, slot + 1));
                plan.add(() -> candidateOutcomes[index][slot] = runOnce(candidate, "candidate", testCase, index, slot + 1));
            }
        }
        if (concurrency == 1) {
            plan.forEach(Runnable::run);
        } else {
            runInParallel(plan);
        }
        return new PairedScores(means(baselineOutcomes), means(candidateOutcomes),
                failures(baselineOutcomes), failures(candidateOutcomes),
                spreads(baselineOutcomes), spreads(candidateOutcomes),
                usage(baselineOutcomes), usage(candidateOutcomes));
    }

    // Reacts to the first failure as it happens, not in queue order: every call after it would be
    // paid for and thrown away. Future.get() makes each run's slot visible to this thread.
    private void runInParallel(List<Runnable> plan) {
        if (plan.isEmpty()) {
            return;
        }
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(concurrency, plan.size()), RepeatedRuns::newThread);
        CompletionService<Void> finished = new ExecutorCompletionService<>(pool);
        try {
            for (Runnable run : plan) {
                finished.submit(run, null);
            }
            for (int i = 0; i < plan.size(); i++) {
                try {
                    finished.take().get();
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof RuntimeException runtime) {
                        throw runtime;
                    }
                    if (cause instanceof Error error) {
                        throw error;
                    }
                    throw new IllegalStateException(cause);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RunFailedException("the comparison was interrupted", e);
        } finally {
            stop(pool);
        }
    }

    // Interrupts the runs still in flight and waits for them, so nothing of this comparison runs on
    // after it returns or fails (in JUnit, @AfterEach comes next, on the same test instance). The
    // wait is bounded: a call that ignores interrupts mustn't hold the failure back for long.
    private static void stop(ExecutorService pool) {
        pool.shutdownNow();
        try {
            pool.awaitTermination(STOP_WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // Daemon threads, so a call that never returns can't keep the JVM alive.
    private static Thread newThread(Runnable task) {
        Thread thread = new Thread(task, "verdict4j-run-" + THREADS.incrementAndGet());
        thread.setDaemon(true);
        return thread;
    }

    private double[] means(Outcome[][] outcomes) {
        double[] means = new double[outcomes.length];
        for (int i = 0; i < outcomes.length; i++) {
            double sum = 0;
            for (Outcome outcome : outcomes[i]) {
                sum += outcome.score();
            }
            means[i] = sum / runs;
        }
        return means;
    }

    private static double[] spreads(Outcome[][] outcomes) {
        double[] spreads = new double[outcomes.length];
        for (int i = 0; i < outcomes.length; i++) {
            double lowest = Double.POSITIVE_INFINITY;
            double highest = Double.NEGATIVE_INFINITY;
            for (Outcome outcome : outcomes[i]) {
                lowest = Math.min(lowest, outcome.score());
                highest = Math.max(highest, outcome.score());
            }
            spreads[i] = outcomes[i].length == 0 ? 0 : highest - lowest;
        }
        return spreads;
    }

    private static RunUsage[][] usage(Outcome[][] outcomes) {
        RunUsage[][] usage = new RunUsage[outcomes.length][];
        for (int i = 0; i < outcomes.length; i++) {
            usage[i] = new RunUsage[outcomes[i].length];
            for (int run = 0; run < outcomes[i].length; run++) {
                usage[i][run] = outcomes[i][run].usage();
            }
        }
        return usage;
    }

    private static List<List<String>> failures(Outcome[][] outcomes) {
        List<List<String>> failures = new ArrayList<>();
        for (Outcome[] caseOutcomes : outcomes) {
            List<String> reasons = new ArrayList<>();
            for (Outcome outcome : caseOutcomes) {
                if (outcome.failure() != null) {
                    reasons.add(outcome.failure());
                }
            }
            failures.add(List.copyOf(reasons));
        }
        return List.copyOf(failures);
    }

    private <C> Outcome runOnce(Trial<C> trial, String side, C testCase, int index, int run) {
        String which = side + " run " + run + " of " + runs;
        String name = testCase instanceof Case c ? "\"" + c.id() + "\"" : String.valueOf(index);
        Outcome outcome;
        // Read whatever the run did, failed check or not: a wrong answer was paid for too. Closed in
        // finally, because pool threads go on to other runs.
        RunMeter meter = RunMeter.open(side, testCase instanceof Case c ? c.id() : "#" + index, run, cache);
        try {
            outcome = trial.run(testCase);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RunFailedException(which + " was interrupted for case " + name, e);
        } catch (AssertionError e) {
            // Pass/fail runs catch their own, so this comes from a scored run. A failed check can't be
            // a score, and turning it into a quiet 0 would skew the result.
            throw new RunFailedException(which + " failed for case " + name
                    + ": a failed check in a scored run stops the comparison, since it can't count as a score", e);
        } catch (Exception | StackOverflowError e) {
            // A stack overflow usually comes from a user's regex on a long answer, e.g. (.|\n)*.
            throw new RunFailedException(which + " failed for case " + name, e);
        } finally {
            meter.close();
        }
        if (!Double.isFinite(outcome.score())) {
            throw new RunFailedException(which + " for case " + name + " scored " + outcome.score(), null);
        }
        return new Outcome(outcome.score(), outcome.failure(), meter.usage());
    }

    private static <C> Trial<C> numeric(Scorer<C> scorer) {
        return testCase -> new Outcome(scorer.score(testCase), null, RunUsage.NONE);
    }

    private static <C> Trial<C> passFail(Scorer.Body<C> body) {
        return testCase -> {
            try {
                body.run(testCase);
                return new Outcome(1, null, RunUsage.NONE);
            } catch (AssertionError failed) {
                return new Outcome(0, failed.getMessage() != null ? failed.getMessage() : failed.toString(),
                        RunUsage.NONE);
            }
        };
    }

    @FunctionalInterface
    private interface Trial<C> {
        Outcome run(C testCase) throws Exception;
    }

    /** One run's score, why it failed if it did, and what its model calls added up to. */
    private record Outcome(double score, String failure, RunUsage usage) {}
}
