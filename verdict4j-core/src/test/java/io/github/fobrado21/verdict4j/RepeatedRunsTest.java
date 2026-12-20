package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class RepeatedRunsTest {

    private static final List<String> CASES =
            IntStream.range(0, 20).mapToObj(Integer::toString).toList();

    @Test
    void runsEveryCaseTheGivenNumberOfTimesOnEachSide() {
        Map<String, Integer> baselineRuns = new HashMap<>();
        Map<String, Integer> candidateRuns = new HashMap<>();

        new RepeatedRuns(5).score(CASES,
                input -> baselineRuns.merge(input, 1, Integer::sum),
                input -> candidateRuns.merge(input, 1, Integer::sum));

        assertEquals(CASES.size(), baselineRuns.size());
        assertEquals(CASES.size(), candidateRuns.size());
        assertTrue(baselineRuns.values().stream().allMatch(runs -> runs == 5), baselineRuns.toString());
        assertTrue(candidateRuns.values().stream().allMatch(runs -> runs == 5), candidateRuns.toString());
    }

    // Each case scores its own index, so score i must land at position i.
    @Test
    void keepsEachScoreWithItsCase() {
        PairedScores scores = new RepeatedRuns(3).score(CASES, Double::parseDouble, Double::parseDouble);

        double[] expected = IntStream.range(0, CASES.size()).asDoubleStream().toArray();
        assertArrayEquals(expected, scores.baseline());
        assertArrayEquals(expected, scores.candidate());
    }

    @Test
    void averagesTheRunsOfEachCase() {
        Map<String, Integer> runsSoFar = new HashMap<>();
        Scorer<String> countsUp = input -> runsSoFar.merge(input, 1, Integer::sum) - 1;

        PairedScores scores = new RepeatedRuns(5).score(CASES, countsUp, input -> 1.0);

        // Each case scores 0, 1, 2, 3, 4 on the baseline, so its average is 2.
        for (int i = 0; i < CASES.size(); i++) {
            assertEquals(2.0, scores.baseline()[i]);
            assertEquals(1.0, scores.candidate()[i]);
        }
    }

    // A provider that slows down or changes mid-session should hit both sides alike.
    @Test
    void alternatesBetweenTheSides() {
        List<String> calls = new ArrayList<>();

        new RepeatedRuns(2).score(List.of("a", "b"),
                input -> { calls.add("baseline " + input); return 1; },
                input -> { calls.add("candidate " + input); return 1; });

        assertEquals(List.of(
                "baseline a", "candidate a", "baseline a", "candidate a",
                "baseline b", "candidate b", "baseline b", "candidate b"), calls);
    }

    // Scoring a failed call as 0 would make that side look worse than it is.
    @Test
    void aFailedRunStopsEverything() {
        List<String> calls = new ArrayList<>();
        Scorer<String> failsOnCaseThree = input -> {
            calls.add(input);
            if (input.equals("3")) {
                throw new IOException("connection reset");
            }
            return 1;
        };

        RunFailedException failure = assertThrows(RunFailedException.class,
                () -> new RepeatedRuns(5).score(CASES, input -> 1, failsOnCaseThree));

        assertEquals("candidate run 1 of 5 failed for case 3", failure.getMessage());
        assertInstanceOf(IOException.class, failure.getCause());
        assertEquals("3", calls.get(calls.size() - 1), "kept running after the failure");
    }

    @Test
    void aScoreThatIsNotANumberStopsEverything() {
        RunFailedException failure = assertThrows(RunFailedException.class,
                () -> new RepeatedRuns(2).score(CASES, input -> Double.NaN, input -> 1));

        assertEquals("baseline run 1 of 2 for case 0 scored NaN", failure.getMessage());
    }

    @Test
    void aClearGainIsCalledBetter() {
        Random random = new Random(10);
        double[] passRate = new double[40];
        for (int i = 0; i < passRate.length; i++) {
            passRate[i] = 0.4 + 0.3 * random.nextDouble();
        }
        Random baselineNoise = new Random(11);
        Random candidateNoise = new Random(12);
        List<Integer> cases = IntStream.range(0, passRate.length).boxed().toList();

        Comparison result = new RepeatedRuns(5).compare(cases,
                i -> baselineNoise.nextDouble() < passRate[i] ? 1 : 0,
                i -> candidateNoise.nextDouble() < passRate[i] + 0.3 ? 1 : 0);

        assertEquals(Verdict.BETTER, result.verdict(), result.toString());
        assertEquals(40, result.cases());
    }

    // A run of checks passes if it finishes and fails on the first failed check. Any AssertionError
    // counts, so AssertJ or JUnit assertions work as checks too.
    @Test
    void aPassFailBodyScoresOneOrZero() {
        Scorer.Body<String> body = input -> {
            if (input.equals("1")) {
                Checks.check("no order number here").contains("1234");
            }
            if (input.equals("2")) {
                throw new AssertionError("from another assertion library");
            }
        };

        PairedScores scores = new RepeatedRuns(2).passFail(List.of("0", "1", "2"), body, body);

        assertArrayEquals(new double[] {1, 0, 0}, scores.baseline());
        assertArrayEquals(new double[] {1, 0, 0}, scores.candidate());
    }

    // The report needs to say why a run failed, not just that it did.
    @Test
    void keepsTheReasonForEveryFailedRun() {
        Map<String, Integer> runsSoFar = new HashMap<>();
        Scorer.Body<String> failsOddRuns = input -> {
            int run = runsSoFar.merge(input, 1, Integer::sum);
            if (run % 2 == 1) {
                throw new AssertionError("run " + run + " of case " + input);
            }
        };

        PairedScores scores = new RepeatedRuns(3).passFail(List.of("a", "b"), input -> { }, failsOddRuns);

        assertEquals(List.of(List.of(), List.of()), scores.baselineFailures());
        assertEquals(List.of(List.of("run 1 of case a", "run 3 of case a"), List.of("run 1 of case b", "run 3 of case b")),
                scores.candidateFailures());
        assertArrayEquals(new double[] {1.0 / 3, 1.0 / 3}, scores.candidate(), 1e-12);
    }

    @Test
    void aFailureWithoutAMessageStillSaysWhatFailed() {
        PairedScores scores = new RepeatedRuns(1).passFail(List.of("a"), input -> { throw new AssertionError(); },
                input -> { });

        assertEquals(List.of(List.of("java.lang.AssertionError")), scores.baselineFailures());
    }

    // Only a failed assertion is a failed run. Anything else (the model call broke, say) still stops
    // the comparison, so it can't drag a side's score down.
    @Test
    void aPassFailBodyStillStopsOnOtherExceptions() {
        Scorer.Body<String> body = input -> {
            throw new IOException("connection reset");
        };

        RunFailedException failure = assertThrows(RunFailedException.class,
                () -> new RepeatedRuns(1).passFail(CASES, body, body));

        assertInstanceOf(IOException.class, failure.getCause());
    }

    @Test
    void namesCasesByTheirIdWhenItHasOne() {
        List<Case> cases = List.of(Case.of("order-7", "x", Map.of()));

        RunFailedException failure = assertThrows(RunFailedException.class,
                () -> new RepeatedRuns(1).passFail(cases, c -> { }, c -> { throw new IOException("timeout"); }));

        assertEquals("candidate run 1 of 1 failed for case \"order-7\"", failure.getMessage());
    }

    // A numeric scorer (a 1-5 judge, say) must never turn an AssertionError into a silent 0.
    @Test
    void anAssertionErrorFromANumericScorerStopsTheComparison() {
        RunFailedException failure = assertThrows(RunFailedException.class,
                () -> new RepeatedRuns(1).score(CASES, input -> { throw new AssertionError("oops"); }, input -> 1));

        assertEquals("baseline run 1 of 1 failed for case 0: a failed check in a scored run stops the comparison, "
                + "since it can't count as a score", failure.getMessage());
        assertInstanceOf(AssertionError.class, failure.getCause());
    }

    // A user's regex like (.|\n)* can overflow the stack on a long answer. Stopping is right (a 0
    // would punish the side with longer answers), but the report must still say which run it was.
    @Test
    void aStackOverflowStillNamesTheRun() {
        Scorer.Body<String> body = input -> {
            throw new StackOverflowError();
        };

        RunFailedException failure = assertThrows(RunFailedException.class,
                () -> new RepeatedRuns(2).passFail(CASES, input -> { }, body));

        assertEquals("candidate run 1 of 2 failed for case 0", failure.getMessage());
        assertInstanceOf(StackOverflowError.class, failure.getCause());
    }

    // The barrier only opens when four runs are in flight at once, so this can't pass sequentially.
    @Test
    void runsUpToTheGivenNumberOfCallsAtOnce() {
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        CyclicBarrier fourAtOnce = new CyclicBarrier(4);
        Scorer.Body<String> body = input -> {
            most.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            try {
                if (input.equals("0")) {
                    fourAtOnce.await(10, TimeUnit.SECONDS);
                }
            } finally {
                inFlight.decrementAndGet();
            }
        };

        PairedScores scores = new RepeatedRuns(2, new PairedBootstrap(), 4).passFail(CASES, body, body);

        assertEquals(4, most.get());
        assertTrue(Arrays.stream(scores.baseline()).allMatch(score -> score == 1), Arrays.toString(scores.baseline()));
    }

    // Each run lands in its own slot, so the order calls finish in can't change anything.
    @Test
    void parallelRunsGiveTheSameScoresAndReasonsAsSequentialOnes() {
        Scorer.Body<String> body = input -> {
            if (Integer.parseInt(input) % 3 == 0) {
                throw new AssertionError("case " + input + " fails");
            }
        };

        PairedScores sequential = new RepeatedRuns(3).passFail(CASES, body, input -> { });
        PairedScores parallel = new RepeatedRuns(3, new PairedBootstrap(), 8).passFail(CASES, body, input -> { });

        assertArrayEquals(sequential.baseline(), parallel.baseline());
        assertArrayEquals(sequential.candidate(), parallel.candidate());
        assertEquals(sequential.baselineFailures(), parallel.baselineFailures());
    }

    // A broken run must stop the rest at once: every call after it would be paid for and thrown away.
    @Test
    void aFailedRunInParallelStopsTheRestAndNamesTheCase() {
        AtomicInteger started = new AtomicInteger();
        AtomicInteger running = new AtomicInteger();
        CountDownLatch never = new CountDownLatch(1);
        // Only the baseline fails, so the first failure to arrive is known: its run 1 of case 0.
        Scorer.Body<String> failsOnCaseZero = input -> {
            started.incrementAndGet();
            running.incrementAndGet();
            try {
                if (input.equals("0")) {
                    throw new IOException("connection reset");
                }
                never.await();
            } finally {
                running.decrementAndGet();
            }
        };
        Scorer.Body<String> waits = input -> {
            started.incrementAndGet();
            running.incrementAndGet();
            try {
                never.await();
            } catch (InterruptedException stopped) {
                Thread.sleep(200); // like a call that takes a moment to wind down
                throw stopped;
            } finally {
                running.decrementAndGet();
            }
        };

        RunFailedException failure = assertThrows(RunFailedException.class,
                () -> new RepeatedRuns(5, new PairedBootstrap(), 2).passFail(CASES, failsOnCaseZero, waits));

        assertEquals("baseline run 1 of 5 failed for case 0", failure.getMessage());
        assertInstanceOf(IOException.class, failure.getCause());
        assertTrue(started.get() < 10, started.get() + " runs started out of 200");
        // Nothing may still run once the comparison has failed: in JUnit, @AfterEach comes next.
        assertEquals(0, running.get(), "runs still going after the comparison failed");
    }

    @Test
    void rejectsAConcurrencyBelowOne() {
        assertThrows(IllegalArgumentException.class, () -> new RepeatedRuns(1, new PairedBootstrap(), 0));
    }

    @Test
    void rejectsFewerThanOneRun() {
        assertThrows(IllegalArgumentException.class, () -> new RepeatedRuns(0));
    }

    @Test
    void rejectsMissingArguments() {
        RepeatedRuns runs = new RepeatedRuns(1);
        Scorer<String> scorer = input -> 1;

        assertThrows(NullPointerException.class, () -> runs.score(null, scorer, scorer));
        assertThrows(NullPointerException.class, () -> runs.score(CASES, null, scorer));
        assertThrows(NullPointerException.class, () -> runs.score(CASES, scorer, null));
    }

    // A field trial's request hung, and the comparison waited on it for good: a run timeout turns
    // that into an error that names the run.
    @Test
    void aRunThatTakesTooLongStopsTheComparisonAndNamesIt() {
        CountDownLatch never = new CountDownLatch(1);
        Thread caller = Thread.currentThread();
        AtomicBoolean elsewhere = new AtomicBoolean();
        Scorer.Body<String> hangsOnCaseThree = input -> {
            elsewhere.compareAndSet(false, Thread.currentThread() != caller);
            if (input.equals("3")) {
                never.await();
            }
        };

        RunFailedException failure = assertThrows(RunFailedException.class, () -> withTimeout(2, 1, 200)
                .passFail(CASES, input -> { }, hangsOnCaseThree));

        assertEquals("candidate run 1 of 2 for case 3 took longer than 200 ms, the run timeout, so the comparison "
                + "stopped", failure.getMessage());
        assertInstanceOf(InterruptedException.class, failure.getCause());
        // At concurrency 1 runs stay on the caller's thread, where a transaction or MDC lives.
        assertFalse(elsewhere.get(), "a run went to another thread");
        assertFalse(Thread.interrupted(), "the timeout's interrupt outlived the run");
        assertNoDeadlineThreadLeft();
    }

    // At concurrency 1 the interrupt lands on the caller's thread, which in JUnit runs the next test.
    // Runs that end right about when the time is up race the timer: whichever wins, the flag must not
    // be left set.
    @Test
    void theTimeoutNeverLeavesAnInterruptOnTheCallersThread() {
        Random random = new Random(7);
        int stopped = 0;
        for (int i = 0; i < 300; i++) {
            long spin = random.nextInt(2_000_000);
            Scorer.Body<String> ignoresInterrupts = input -> {
                long end = System.nanoTime() + spin;
                while (System.nanoTime() < end) {
                    Thread.onSpinWait();
                }
            };
            try {
                withTimeout(1, 1, 1).passFail(CASES.subList(0, 2), ignoresInterrupts, ignoresInterrupts);
            } catch (RunFailedException e) {
                assertTrue(e.getMessage().contains("took longer than 1 ms"), e.getMessage());
                stopped++;
            }
            assertFalse(Thread.interrupted(), "left interrupted after round " + i);
        }
        assertTrue(stopped > 0, "no run ever took too long, so the race wasn't run");
    }

    // Trial 1's hang had two pool threads stuck in a call. One that ignores the interrupt still can't
    // hold the comparison: the timer reports it.
    @Test
    void aRunThatIgnoresTheInterruptStillStopsAParallelComparison() {
        AtomicBoolean release = new AtomicBoolean();
        Scorer.Body<String> stuckOnCaseZero = input -> {
            while (input.equals("0") && !release.get()) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException ignored) {
                    // like a blocking socket read, which an interrupt doesn't end
                }
            }
        };
        try {
            RunFailedException failure = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThrows(
                    RunFailedException.class, () -> withTimeout(2, 2, 200).passFail(CASES, stuckOnCaseZero, input -> { })));

            assertEquals("baseline run 1 of 2 for case 0 took longer than 200 ms, the run timeout, so the comparison "
                    + "stopped", failure.getMessage());
        } finally {
            release.set(true);
        }
    }

    @Test
    void runsWithinTheTimeoutAreScoredAsUsual() {
        PairedScores scores = withTimeout(3, 4, 10_000).passFail(CASES,
                input -> { }, input -> check(Integer.parseInt(input) % 2 == 0));

        assertTrue(Arrays.stream(scores.baseline()).allMatch(score -> score == 1));
        assertEquals(10, Arrays.stream(scores.candidate()).filter(score -> score == 1).count());
        assertNoDeadlineThreadLeft();
    }

    @Test
    void theTimeoutReadsAsPeopleWriteIt() {
        assertEquals("200 ms", RepeatedRuns.words(Duration.ofMillis(200)));
        assertEquals("1500 ms", RepeatedRuns.words(Duration.ofMillis(1500)));
        assertEquals("90 s", RepeatedRuns.words(Duration.ofSeconds(90)));
        assertEquals("5 min", RepeatedRuns.words(Duration.ofMinutes(5)));
        assertEquals("2 h", RepeatedRuns.words(Duration.ofHours(2)));
    }

    private static RepeatedRuns withTimeout(int runs, int concurrency, long millis) {
        return new RepeatedRuns(runs, new PairedBootstrap(), concurrency, null, Duration.ofMillis(millis),
                Duration.ofMillis(100));
    }

    private static void check(boolean passed) {
        if (!passed) {
            throw new AssertionError("odd");
        }
    }

    // The timer is a daemon either way, but one per comparison mustn't pile up in a long test run.
    private static void assertNoDeadlineThreadLeft() {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (Thread.getAllStackTraces().keySet().stream()
                .anyMatch(thread -> thread.getName().startsWith("verdict4j-deadline-") && thread.isAlive())) {
            assertTrue(System.nanoTime() < until, "a deadline thread is still alive");
            Thread.onSpinWait();
        }
    }

    @Test
    void anEmptyCaseListGivesNoScores() {
        PairedScores scores = new RepeatedRuns(3).score(List.of(), input -> 1, input -> 1);

        assertTrue(scores.baseline().length == 0 && scores.candidate().length == 0);
    }
}
