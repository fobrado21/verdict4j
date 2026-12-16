package io.github.fobrado21.verdict4j;

import static io.github.fobrado21.verdict4j.Checks.check;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The response cache: a second metric on the same versions pays for nothing, and nothing else changes. */
class CacheTest {

    private static final List<Case> CASES = IntStream.range(0, 20)
            .mapToObj(i -> Case.of("c-" + i, "order " + (4100 + i), Map.of()))
            .toList();
    private static final int RUNS = 2;
    private static final int ALL_CALLS = CASES.size() * RUNS * 2;

    @AfterEach
    void restoreTheClock() {
        RunMeter.clock = System::nanoTime;
    }

    /** Answers with a new number on every call, so two calls never look alike by accident. */
    private static final class Counting implements Model {
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public ModelResponse generate(ModelRequest request) {
            int call = calls.incrementAndGet();
            return ModelResponse.of(request.userMessage() + " #" + call, 100, 10);
        }
    }

    private static Experiment cached(ResponseCache cache) {
        return Experiment.of(CASES).withRuns(RUNS).withCache(cache);
    }

    // Two metrics over the same versions: the second one pays for nothing.
    @Test
    void aSecondMetricOnTheSameVersionsMakesNoCalls() {
        Counting model = new Counting();
        PromptUnderTest before = PromptUnderTest.of("old", model);
        PromptUnderTest after = PromptUnderTest.of("new", model);
        ResponseCache cache = ResponseCache.inMemory();
        List<String> firstAnswers = Collections.synchronizedList(new ArrayList<>());
        List<String> secondAnswers = Collections.synchronizedList(new ArrayList<>());

        cached(cache).compare(before, after, (c, version) -> firstAnswers.add(version.run(c.input())));
        cached(cache).compare(before, after, (c, version) -> secondAnswers.add(version.run(c.input())));

        assertEquals(ALL_CALLS, model.calls.get());
        assertEquals(firstAnswers, secondAnswers, "the second metric sees exactly the same answers");
    }

    @Test
    void withoutACacheEveryComparisonCallsAgain() {
        Counting model = new Counting();
        PromptUnderTest version = PromptUnderTest.of("p", model);

        Experiment.of(CASES).withRuns(RUNS).compare(version, version, (c, v) -> v.run(c.input()));
        Experiment.of(CASES).withRuns(RUNS).compare(version, version, (c, v) -> v.run(c.input()));

        assertEquals(2 * ALL_CALLS, model.calls.get());
    }

    // The same version on both sides must still get independent answers, or a no-change comparison
    // would look perfectly certain.
    @Test
    void theTwoSidesNeverShareAnAnswer() {
        Counting model = new Counting();
        PromptUnderTest same = PromptUnderTest.of("p", model);
        List<String> baseline = Collections.synchronizedList(new ArrayList<>());
        List<String> candidate = Collections.synchronizedList(new ArrayList<>());

        cached(ResponseCache.inMemory()).compare(same, same, (c, version) -> {
            String answer = version.run(c.input());
            (RunMeter.current().side().equals("baseline") ? baseline : candidate).add(answer);
        });

        assertEquals(ALL_CALLS, model.calls.get());
        assertTrue(Collections.disjoint(baseline, candidate));
    }

    // Repeated runs measure how much the model varies, so each run needs its own answer; so does
    // each call when a body asks twice, and each case even when two share an input.
    @Test
    void eachRunEachCaseAndEachCallGetTheirOwnAnswer() {
        Counting model = new Counting();
        List<Case> sameInput = IntStream.range(0, 10).mapToObj(i -> Case.of("c-" + i, "same input", Map.of())).toList();
        List<String> answers = Collections.synchronizedList(new ArrayList<>());

        Experiment.of(sameInput).withRuns(3).withCache(ResponseCache.inMemory()).compare(
                PromptUnderTest.of("p", model), PromptUnderTest.of("p", model), (c, version) -> {
                    answers.add(version.run(c.input()));
                    answers.add(version.run(c.input()));
                });

        assertEquals(10 * 3 * 2 * 2, model.calls.get());
        assertEquals(answers.size(), answers.stream().distinct().count(), "no two calls shared an answer");
    }

    @Test
    void runsBeyondTheCachedOnesAreNewCalls() {
        Counting model = new Counting();
        PromptUnderTest version = PromptUnderTest.of("p", model);
        ResponseCache cache = ResponseCache.inMemory();

        Experiment.of(CASES).withRuns(2).withCache(cache).compare(version, version, (c, v) -> v.run(c.input()));
        Experiment.of(CASES).withRuns(5).withCache(cache).compare(version, version, (c, v) -> v.run(c.input()));

        assertEquals(CASES.size() * 5 * 2, model.calls.get());
    }

    // Two metrics running at the same time, as with JUnit's parallel execution: one call per answer.
    @Test
    void twoComparisonsAskingForTheSameAnswersAtOnceMakeOneCallEach() {
        Model slow = new Model() {
            final AtomicInteger calls = new AtomicInteger();

            @Override
            public ModelResponse generate(ModelRequest request) {
                calls.incrementAndGet();
                try {
                    Thread.sleep(1);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return ModelResponse.of(request.userMessage());
            }

            @Override
            public String toString() {
                return String.valueOf(calls.get());
            }
        };
        PromptUnderTest before = PromptUnderTest.of("old", slow);
        PromptUnderTest after = PromptUnderTest.of("new", slow);
        ResponseCache cache = ResponseCache.inMemory();
        Runnable metric = () -> cached(cache).withConcurrency(4).compare(before, after, (c, v) -> v.run(c.input()));

        CompletableFuture.allOf(CompletableFuture.runAsync(metric), CompletableFuture.runAsync(metric)).join();

        assertEquals(String.valueOf(ALL_CALLS), slow.toString());
    }

    @Test
    void aFailedCallIsntKept() {
        AtomicInteger calls = new AtomicInteger();
        Model failsOnce = request -> {
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("connection reset");
            }
            return ModelResponse.of("answer");
        };
        PromptUnderTest version = PromptUnderTest.of("p", failsOnce);
        ResponseCache cache = ResponseCache.inMemory();

        assertThrows(RunFailedException.class, () -> cached(cache).compare(version, version, (c, v) -> v.run(c.input())));
        cached(cache).compare(version, version, (c, v) -> v.run(c.input()));

        assertEquals(1 + ALL_CALLS, calls.get(), "the call that failed was made again");
    }

    // An empty reply or a refusal is an answer that scores 0. Asking again for only those would lift
    // the pass rate.
    @Test
    void anEmptyAnswerIsKeptLikeAnyOther() {
        AtomicInteger calls = new AtomicInteger();
        Model empty = request -> {
            calls.incrementAndGet();
            return ModelResponse.of("");
        };
        PromptUnderTest version = PromptUnderTest.of("p", empty);
        ResponseCache cache = ResponseCache.inMemory();

        cached(cache).compare(version, version, (c, v) -> check(v.run(c.input())).contains("x"));
        cached(cache).compare(version, version, (c, v) -> check(v.run(c.input())).contains("x"));

        assertEquals(ALL_CALLS, calls.get());
    }

    // A cached answer took no time now, but it describes the version as when it was asked.
    @Test
    void aCachedAnswerKeepsTheLatencyItWasRecordedWith() {
        AtomicLong now = new AtomicLong();
        RunMeter.clock = now::get;
        AtomicInteger calls = new AtomicInteger();
        Model model = request -> {
            // The first 40 calls take 10 ms, later ones 30 ms.
            now.addAndGet((calls.incrementAndGet() <= ALL_CALLS ? 10 : 30) * 1_000_000L);
            return ModelResponse.of("answer");
        };
        PromptUnderTest version = PromptUnderTest.of("p", model);
        ResponseCache cache = ResponseCache.inMemory();

        ExperimentResult first = Experiment.of(CASES).withRuns(2).withCache(cache).compare(version, version, (c, v) -> v.run(c.input()));
        ExperimentResult second = Experiment.of(CASES).withRuns(4).withCache(cache).compare(version, version, (c, v) -> v.run(c.input()));

        assertEquals(0.010, first.latencySeconds().orElseThrow().baseline(), 1e-12);
        assertEquals(0.020, second.latencySeconds().orElseThrow().baseline(), 1e-12, "2 runs replayed at 10 ms, 2 new at 30 ms");
    }

    // The price is applied after the cache: changing it needs no new calls and shows the new cost.
    @Test
    void aNewPriceNeedsNoNewCalls() {
        Counting model = new Counting();
        ResponseCache cache = ResponseCache.inMemory();
        Price cheap = Price.usdPerMillionTokens(1, 1);
        Price dear = Price.usdPerMillionTokens(10, 10);

        ExperimentResult first = cached(cache).compare(
                PromptUnderTest.of("p", model.withPrice(cheap)), PromptUnderTest.of("q", model.withPrice(cheap)),
                (c, v) -> v.run(c.input()));
        ExperimentResult second = cached(cache).compare(
                PromptUnderTest.of("p", model.withPrice(dear)), PromptUnderTest.of("q", model.withPrice(dear)),
                (c, v) -> v.run(c.input()));

        assertEquals(ALL_CALLS, model.calls.get());
        assertEquals(110 / 1e6, first.costUsd().orElseThrow().baseline(), 1e-15);
        assertEquals(1100 / 1e6, second.costUsd().orElseThrow().baseline(), 1e-15);
    }

    // Another model is another answer, even with the same prompt: a model switch must never see the
    // old model's answers.
    @Test
    void anotherModelIsNeverServedTheFirstOnesAnswers() {
        Counting large = new Counting();
        Counting small = new Counting();
        ResponseCache cache = ResponseCache.inMemory();

        cached(cache).compare(PromptUnderTest.of("p", large), PromptUnderTest.of("p", large), (c, v) -> v.run(c.input()));
        cached(cache).compare(PromptUnderTest.of("p", large), PromptUnderTest.of("p", small), (c, v) -> v.run(c.input()));

        assertEquals(ALL_CALLS, large.calls.get());
        assertEquals(CASES.size() * RUNS, small.calls.get());
    }

    @Test
    void theSummarySaysWhatCameFromTheCacheAndSpendsOnlyOnNewCalls() {
        Counting model = new Counting();
        Model priced = model.withPrice(Price.usdPerMillionTokens(1, 1));
        PromptUnderTest version = PromptUnderTest.of("p", priced);
        ResponseCache cache = ResponseCache.inMemory();

        ExperimentResult first = Experiment.of(CASES).withRuns(2).withCache(cache).compare(version, version, (c, v) -> v.run(c.input()));
        ExperimentResult mixed = Experiment.of(CASES).withRuns(4).withCache(cache).compare(version, version, (c, v) -> v.run(c.input()));
        ExperimentResult replayed = Experiment.of(CASES).withRuns(4).withCache(cache).compare(version, version, (c, v) -> v.run(c.input()));

        assertTrue(first.summary().contains("\nspent      $0.0088 on 80 answers"), first.summary());
        assertFalse(first.summary().contains("cache"), first.summary());
        assertTrue(mixed.summary().contains("\nspent      $0.0088 on 80 answers"), mixed.summary());
        assertTrue(mixed.summary().contains("\ncache      80 of 160 answers came from the cache"), mixed.summary());
        assertFalse(replayed.summary().contains("spent"), replayed.summary());
        assertTrue(replayed.summary().contains("\ncache      all 160 answers came from the cache"), replayed.summary());
        assertEquals(mixed.costUsd(), replayed.costUsd(), "a cached answer still costs what it cost");
    }

    @Test
    void refusesAMissingCache() {
        assertThrows(NullPointerException.class, () -> Experiment.of(CASES).withCache(null));
    }
}
