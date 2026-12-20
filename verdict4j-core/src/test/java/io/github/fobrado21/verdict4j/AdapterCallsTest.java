package io.github.fobrado21.verdict4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.fobrado21.verdict4j.internal.Calls;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * What a framework adapter records through {@link Calls}: calls that don't go through
 * {@link PromptUnderTest}, from the run's thread or a framework's own.
 */
class AdapterCallsTest {

    private static final List<Case> CASES = IntStream.range(0, 20)
            .mapToObj(i -> Case.of("c-" + i, "input " + i, Map.of()))
            .toList();

    @Test
    void outsideARunThereIsNone() {
        assertNull(Calls.current());
    }

    // As an adapter records a framework's call: the old version used 100 tokens in, the new one 120.
    @Test
    void recordsTimeTokensAndCost() {
        ExperimentResult result = Experiment.of(CASES).withRuns(2).compare("old", "new", (c, version) ->
                Calls.current().record(2_000_000L, version.equals("old") ? 100L : 120L, 10L,
                        version.equals("old") ? 0.001 : 0.0012));

        assertEquals(100, result.inputTokens().orElseThrow().baseline(), 1e-9);
        assertEquals(120, result.inputTokens().orElseThrow().candidate(), 1e-9);
        assertEquals(10, result.outputTokens().orElseThrow().candidate(), 1e-9);
        assertEquals(0.0012, result.costUsd().orElseThrow().candidate(), 1e-12);
        assertEquals(0.002, result.latencySeconds().orElseThrow().baseline(), 1e-12);
        assertTrue(result.summary().contains("\nspent      $0.088 on 80 answers"), result.summary());
    }

    // A framework that calls back on its own thread: the adapter captured the run on the run's thread.
    @Test
    void aRunCapturedOnItsThreadRecordsFromAnother() {
        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare("old", "new", (c, version) -> {
            Calls.Run run = Calls.current();
            Thread callback = new Thread(() -> run.record(1_000_000L, 50L, 5L, null));
            callback.start();
            callback.join();
        });

        assertEquals(50, result.inputTokens().orElseThrow().baseline(), 1e-9);
        assertEquals(Optional.empty(), result.costUsd(), "no price, no cost");
    }

    // A framework's next call, made from its callback, counts for the run it was bound to.
    @Test
    void callsMadeWhileBoundCountForThatRun() {
        Model model = request -> ModelResponse.of("answer", 30, 3);
        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare("old", "new", (c, version) -> {
            Calls.Run run = Calls.current();
            Thread callback = new Thread(() -> run.bind(() -> PromptUnderTest.of(version, model).run(c.input())));
            callback.start();
            callback.join();
        });

        assertEquals(30, result.inputTokens().orElseThrow().baseline(), 1e-9);
    }

    // Unknown is never 0: one call without counts leaves the run's tokens unknown.
    @Test
    void aCallWithoutCountsLeavesTheRunsTokensUnknown() {
        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare("old", "new", (c, version) -> {
            Calls.current().record(1_000_000L, 40L, 4L, null);
            if (version.equals("new") && c.id().equals("c-3")) {
                Calls.current().record(1_000_000L, null, null, null);
            }
        });

        assertEquals(Optional.empty(), result.inputTokens());
        assertTrue(result.summary().contains("\ntokens     not measured: 1 of 40 runs came without token counts"),
                result.summary());
    }

    // A call the adapter couldn't measure makes the run's figures unknown, rather than smaller.
    @Test
    void anUnmeasuredCallLeavesEveryFigureOfItsRunUnknown() {
        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare("old", "new", (c, version) -> {
            Calls.current().record(3_000_000L, 40L, 4L, 0.0001);
            if (version.equals("old") && c.id().equals("c-0")) {
                Calls.current().recordUnmeasured();
            }
        });

        assertEquals(Optional.empty(), result.latencySeconds());
        assertEquals(Optional.empty(), result.inputTokens());
        assertEquals(Optional.empty(), result.costUsd());
        assertTrue(result.summary().contains("\nlatency    not measured: 1 of 40 runs made no call verdict4j could time"),
                result.summary());
    }

    // A metered call on a thread no run is bound to could belong to any run going on: rather than
    // leave it out, which would make the run look cheaper, the run reads as not measured.
    @Test
    void aCallNoRunIsBoundToLeavesTheRunsGoingOnUnmeasured() {
        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare("old", "new", (c, version) -> {
            Calls.current().record(1_000_000L, 40L, 4L, null);
            if (version.equals("new") && c.id().equals("c-7")) {
                Thread elsewhere = new Thread(Calls::unattributed);
                elsewhere.start();
                elsewhere.join();
            }
        });

        assertEquals(Optional.empty(), result.inputTokens());
        assertTrue(result.summary().contains("\ntokens     not measured: 1 of 40 runs came without token counts"),
                result.summary());
    }

    @Test
    void outsideAComparisonACallNoRunIsBoundToChangesNothing() {
        Calls.unattributed();

        ExperimentResult result = Experiment.of(CASES).withRuns(1).compare("old", "new",
                (c, version) -> Calls.current().record(1_000_000L, 40L, 4L, null));

        assertEquals(40, result.inputTokens().orElseThrow().baseline(), 1e-9);
    }

    // A callback that comes after its run ended can't change a result.
    @Test
    void aRunThatEndedIgnoresWhatItsTold() {
        AtomicReference<Calls.Run> kept = new AtomicReference<>();
        RunMeter meter = RunMeter.open("baseline", "c-0", 1, null);
        try {
            kept.set(Calls.current());
            kept.get().record(1_000_000L, 10L, 1L, null);
        } finally {
            meter.close();
        }

        kept.get().record(5_000_000L, 1_000L, 100L, 1.0);
        kept.get().recordUnmeasured();

        RunMeter.RunUsage usage = meter.usage();
        assertEquals(1, usage.calls());
        assertEquals(10, usage.inputTokens());
        assertTrue(usage.timed() && usage.tokensKnown());
        assertNull(Calls.current(), "closing put back what was there before");
    }
}
