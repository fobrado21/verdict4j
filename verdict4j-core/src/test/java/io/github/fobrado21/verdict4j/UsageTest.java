package io.github.fobrado21.verdict4j;

import static io.github.fobrado21.verdict4j.Checks.check;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Tokens, latency and cost per answer: how they're recorded during runs and how they're reported. */
class UsageTest {

    private static final List<Case> CASES = IntStream.range(0, 20)
            .mapToObj(i -> Case.of("c-" + i, "order " + (4100 + i) + "?".repeat(i), Map.of()))
            .toList();
    private static final Price PRICE = Price.usdPerMillionTokens(0.15, 0.60);

    @AfterEach
    void restoreTheClock() {
        RunMeter.clock = System::nanoTime;
    }

    // Input tokens follow the length of the request, so a longer prompt costs more on every case.
    private static Model tokenCounting() {
        return request -> ModelResponse.of("answer",
                request.systemPrompt().length() + request.userMessage().length(), 10);
    }

    @Test
    void reportsTokensAndCostPerAnswer() {
        Model model = tokenCounting().withPrice(PRICE);
        ExperimentResult result = Experiment.of(CASES).withRuns(2).compare(
                PromptUnderTest.of("short", model), PromptUnderTest.of("a longer prompt", model),
                (c, version) -> version.run(c.input()));

        double meanInput = CASES.stream().mapToInt(c -> c.input().length()).average().orElseThrow();
        Change input = result.inputTokens().orElseThrow();
        assertEquals(5 + meanInput, input.baseline(), 1e-9);
        assertEquals(15 + meanInput, input.candidate(), 1e-9);
        assertEquals(10, input.difference(), 1e-9);
        assertEquals(10, input.interval().lower(), 1e-9, "every case grew by the same 10 tokens");
        assertEquals(10, input.interval().upper(), 1e-9);
        assertEquals(10, result.outputTokens().orElseThrow().baseline(), 1e-9);
        Change cost = result.costUsd().orElseThrow();
        assertEquals(PRICE.costUsd(0, 10) + (5 + meanInput) * 0.15 / 1e6, cost.baseline(), 1e-15);
        assertEquals(10 * 0.15 / 1e6, cost.difference(), 1e-15);
    }

    @Test
    void timesEachModelCall() {
        AtomicLong now = new AtomicLong();
        RunMeter.clock = now::get;
        Model slowerForLongPrompts = request -> {
            now.addAndGet(request.systemPrompt().length() * 1_000_000L);
            return ModelResponse.of("answer");
        };

        ExperimentResult result = Experiment.of(CASES).withRuns(2).compare(
                PromptUnderTest.of("ab", slowerForLongPrompts), PromptUnderTest.of("abcde", slowerForLongPrompts),
                (c, version) -> version.run(c.input()));

        Change latency = result.latencySeconds().orElseThrow();
        assertEquals(0.002, latency.baseline(), 1e-12);
        assertEquals(0.005, latency.candidate(), 1e-12);
        assertEquals(0.003, latency.difference(), 1e-12);
        assertEquals(Optional.empty(), result.inputTokens(), "this model didn't count tokens");
        assertEquals(Optional.empty(), result.costUsd());
    }

    // Several calls in one run add up, like a pipeline that asks twice.
    @Test
    void addsUpTheCallsOfOneRun() {
        Model model = tokenCounting().withPrice(PRICE);
        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare(
                PromptUnderTest.of("one", model), PromptUnderTest.of("one", model),
                (c, version) -> {
                    version.run("x");
                    version.run("yy");
                });

        assertEquals(3 + 1 + 3 + 2, result.inputTokens().orElseThrow().baseline(), 1e-9);
        assertEquals(20, result.outputTokens().orElseThrow().baseline(), 1e-9);
    }

    // A wrong answer was still paid for. Leaving failed runs out would make the side that fails
    // more often look cheaper.
    @Test
    void countsRunsWhoseCheckFailed() {
        Model model = tokenCounting().withPrice(PRICE);
        ExperimentResult result = Experiment.of(CASES).withRuns(2).compare(
                PromptUnderTest.of("short", model), PromptUnderTest.of("short", model),
                (c, version) -> check(version.run(c.input())).contains("never there"));

        assertEquals(0, result.comparison().candidateMean());
        assertTrue(result.costUsd().orElseThrow().baseline() > 0);
    }

    // Only the version's own calls count. A judge or any direct model call made in the body
    // must not show up as the version's cost.
    @Test
    void ignoresModelCallsThatDontGoThroughThePrompt() {
        Model model = tokenCounting().withPrice(PRICE);
        Model judge = request -> ModelResponse.of("5", 5000, 1).withCostUsd(1.0);
        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare(
                PromptUnderTest.of("short", model), PromptUnderTest.of("short", model),
                (c, version) -> judge.generate(ModelRequest.of("rate this", version.run(c.input()))));

        assertTrue(result.costUsd().orElseThrow().baseline() < 0.001);
        assertEquals(10, result.outputTokens().orElseThrow().candidate(), 1e-9);
    }

    // A pipeline that never calls PromptUnderTest.run measured nothing, which is not the same as 0.
    @Test
    void measuresNothingWithoutPromptUnderTest() {
        Model model = tokenCounting().withPrice(PRICE);
        ExperimentResult result = Experiment.of(CASES).withRuns(2).compare(model, model,
                (c, version) -> version.generate(ModelRequest.of("", c.input())));

        assertEquals(Optional.empty(), result.latencySeconds());
        assertEquals(Optional.empty(), result.inputTokens());
        assertEquals(Optional.empty(), result.outputTokens());
        assertEquals(Optional.empty(), result.costUsd());
        assertFalse(result.summary().contains("latency"), result.summary());
        assertFalse(result.summary().contains("not measured"), result.summary());
    }

    // Comparing only the runs that were measured would drop data from one side. Better to say so.
    @Test
    void saysWhenSomeRunsWerentMeasured() {
        Model model = tokenCounting().withPrice(PRICE);
        ExperimentResult result = Experiment.of(CASES).withRuns(2).compare(
                PromptUnderTest.of("short", model), PromptUnderTest.of("short", model),
                (c, version) -> {
                    if (!c.id().equals("c-3")) {
                        version.run(c.input());
                    }
                });

        assertEquals(Optional.empty(), result.latencySeconds());
        assertEquals(Optional.empty(), result.costUsd());
        assertTrue(result.summary().contains(
                "\nlatency    not measured: 4 of 80 runs made no call through PromptUnderTest.run"), result.summary());
        assertTrue(result.summary().contains("\ntokens     not measured: 4 of 80 runs came without token counts"),
                result.summary());
        assertTrue(result.summary().contains("\ncost       not measured: 4 of 80 runs came without a cost"),
                result.summary());
    }

    @Test
    void leavesTheCostOutWithoutAPrice() {
        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare(
                PromptUnderTest.of("short", tokenCounting()), PromptUnderTest.of("short", tokenCounting()),
                (c, version) -> version.run(c.input()));

        assertTrue(result.inputTokens().isPresent());
        assertEquals(Optional.empty(), result.costUsd());
        assertFalse(result.summary().contains("cost"), result.summary());
        assertFalse(result.summary().contains("spent"), result.summary());
    }

    // Each run's usage has its own slot, so running 4 at a time gives the same numbers.
    @Test
    void runningSeveralAtOnceGivesTheSameNumbers() {
        Model model = request -> {
            int asked = (int) (Math.abs(request.userMessage().hashCode()) % 7);
            return ModelResponse.of("answer", request.userMessage().length() + asked, asked * 3L);
        };
        PromptUnderTest before = PromptUnderTest.of("", model.withPrice(PRICE));
        PromptUnderTest after = PromptUnderTest.of("", model.withPrice(Price.usdPerMillionTokens(1, 2)));
        CaseRun<PromptUnderTest> run = (c, version) -> version.run(c.input() + c.id());

        ExperimentResult sequential = Experiment.of(CASES).withRuns(3).compare(before, after, run);
        ExperimentResult parallel = Experiment.of(CASES).withRuns(3).withConcurrency(4).compare(before, after, run);

        assertEquals(sequential.inputTokens(), parallel.inputTokens());
        assertEquals(sequential.outputTokens(), parallel.outputTokens());
        assertEquals(sequential.costUsd(), parallel.costUsd());
    }

    // Pool threads run one run after another. One run's calls must never leak into the next.
    @Test
    void aReusedThreadStartsEachRunWithNothingRecorded() {
        Model model = tokenCounting();
        ExperimentResult result = Experiment.of(CASES).withRuns(2).withConcurrency(2).compare(
                PromptUnderTest.of("short", model), PromptUnderTest.of("short", model),
                (c, version) -> {
                    if (Integer.parseInt(c.id().substring(2)) % 2 == 0) {
                        version.run(c.input());
                    }
                });

        assertEquals(Optional.empty(), result.inputTokens());
        assertTrue(result.summary().contains("40 of 80 runs made no call"), result.summary());
        assertNull(RunMeter.current(), "nothing is left on the caller's thread");
    }

    @Test
    void leavesNothingBehindWhenAComparisonStops() {
        assertThrows(RunFailedException.class, () -> Experiment.of(CASES).compare("a", "b", (c, version) -> {
            throw new IllegalStateException("the model call failed");
        }));

        assertNull(RunMeter.current());
        assertEquals("answer", PromptUnderTest.of("", tokenCounting()).run("outside any comparison"));
    }

    @Test
    void summarisesTokensAndCostWithRealisticPrices() {
        Model model = tokenCounting().withPrice(PRICE);
        ExperimentResult result = Experiment.of(CASES).withRuns(5).compare(
                PromptUnderTest.of("You help with orders.", model),
                PromptUnderTest.of("You help with orders. Always repeat the order number.", model),
                (c, version) -> version.run(c.input()));

        // 20 cases, 5 runs, 2 sides: 200 answers of roughly $0.00001 each.
        String summary = result.summary();
        assertTrue(summary.contains("\ntokens in  41 -> 73 per answer, +79%\n"), summary);
        assertTrue(summary.contains("\ntokens out 10 -> 10 per answer, +0.0%\n"), summary);
        assertTrue(summary.contains("\ncost       $0.000012 -> $0.000017 per answer, +40%\n"), summary);
        assertTrue(summary.contains("\nspent      $0.0029 on 200 answers"), summary);
        assertFalse(summary.contains("latency"), "below 1 ms an answer is no model call worth timing: " + summary);
    }

    @Test
    void summarisesLatencyWithItsInterval() {
        AtomicLong now = new AtomicLong();
        RunMeter.clock = now::get;
        Model model = request -> {
            long millis = 400 + request.userMessage().length() * 10L + (request.systemPrompt().isEmpty() ? 0 : 100);
            now.addAndGet(millis * 1_000_000L);
            return ModelResponse.of("answer");
        };
        ExperimentResult result = Experiment.of(CASES).withRuns(2).compare(
                PromptUnderTest.of("", model), PromptUnderTest.of("x", model), (c, version) -> version.run(c.input()));

        // Every case slowed by exactly 100 ms, so the interval is that one number and isn't repeated.
        assertTrue(result.summary().contains("\nlatency    595 ms -> 695 ms per answer, +17%\n"), result.summary());
    }

    @Test
    void summarisesLatencyThatVariesByCaseWithAnInterval() {
        AtomicLong now = new AtomicLong();
        RunMeter.clock = now::get;
        Model model = request -> {
            int length = request.userMessage().length();
            long millis = 1000 + length * 50L + (request.systemPrompt().isEmpty() ? 0 : 100 + (length % 5) * 40);
            now.addAndGet(millis * 1_000_000L);
            return ModelResponse.of("answer");
        };
        ExperimentResult result = Experiment.of(CASES).withRuns(2).compare(
                PromptUnderTest.of("", model), PromptUnderTest.of("x", model), (c, version) -> version.run(c.input()));

        assertTrue(result.summary().matches("(?s).*\nlatency    1\\.9\\d s -> 2\\.1\\d s per answer, \\+9%, "
                + "95% interval \\+[78]% to \\+1\\d%\n.*"), result.summary());
    }

    @Test
    void notesThatLatencyIncludesWaitingWhenRunsOverlap() {
        Model model = request -> {
            try {
                Thread.sleep(2);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return ModelResponse.of("answer");
        };
        ExperimentResult result = Experiment.of(CASES).withRuns(1).withConcurrency(4).compare(
                PromptUnderTest.of("", model), PromptUnderTest.of("x", model), (c, version) -> version.run(c.input()));

        assertTrue(result.summary().contains("\nlatency    "), result.summary());
        assertTrue(result.summary().contains(
                "\nnote       runs went 4 at a time, so latency includes any wait at the server"), result.summary());
    }
}
